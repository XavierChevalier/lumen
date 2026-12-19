package app.lumen.assistant

import android.app.Application
import android.app.KeyguardManager
import app.lumen.assistant.data.OkHttpFileDownloader
import app.lumen.assistant.data.OkHttpTransport
import app.lumen.assistant.data.SettingsStore
import app.lumen.assistant.device.AndroidContactDirectory
import app.lumen.assistant.device.AndroidDeviceLauncher
import app.lumen.assistant.device.AndroidMessageSender
import app.lumen.assistant.device.AssistantHost
import app.lumen.assistant.speech.SpeechInput
import app.lumen.assistant.speech.SpeechOutput
import app.lumen.assistant.ui.AssistantController
import app.lumen.assistant.update.AndroidApkInstaller
import app.lumen.assistant.update.UpdateController
import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.ConversationMemory
import app.lumen.core.agent.PromptContext
import app.lumen.core.agent.ToolRegistry
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.llm.anthropic.AnthropicClient
import app.lumen.core.llm.anthropic.AnthropicConfig
import app.lumen.core.tools.code.JeevesTasks
import app.lumen.core.tools.code.claudeCodeTools
import app.lumen.core.tools.device.deviceTools
import app.lumen.core.tools.github.GitHubClient
import app.lumen.core.tools.github.gitHubTools
import app.lumen.core.tools.home.HomeAssistTool
import app.lumen.core.tools.home.HomeAssistantClient
import app.lumen.core.tools.home.HomeAssistantConfig
import app.lumen.core.tools.home.HomeCallServiceTool
import app.lumen.core.tools.home.HomeListEntitiesTool
import app.lumen.core.tools.web.PerplexityConfig
import app.lumen.core.tools.web.WebSearchTool
import app.lumen.core.update.GitHubReleaseUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.io.File
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Composition root (manual DI: small graph, zero codegen, trivially testable). */
class AppContainer(private val app: Application) {
    val settings = SettingsStore(app)
    val host = AssistantHost()

    private val http = OkHttpTransport(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build(),
    )
    private val memory = ConversationMemory(clock = System::currentTimeMillis)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)

    private val launcher = AndroidDeviceLauncher(app, host)
    private val contacts = AndroidContactDirectory(app)
    private val sender = AndroidMessageSender(app, launcher) { settings.current.autoSend }

    private val llm = AnthropicClient(http) {
        AnthropicConfig.of(model = settings.current.model.trim(), apiKey = settings.current.anthropicKey, jeeves = jeeves())
    }
    private val jeevesTasks = JeevesTasks(http, ::jeeves)
    private val homeAssistant = HomeAssistantClient(http) {
        HomeAssistantConfig(settings.current.homeAssistantUrl.trim(), settings.current.homeAssistantToken)
    }
    private val github = GitHubClient(http, { settings.current.githubToken })

    private fun jeeves() = JeevesConfig(settings.current.jeevesUrl, settings.current.jeevesToken)

    val speechInput by lazy { SpeechInput(app) }
    val speechOutput by lazy { SpeechOutput(app) }

    /** Réglages › Mise à jour. Outlives the activity: a rotation does not restart a download. */
    val updates by lazy {
        val downloads = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        UpdateController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            updater = GitHubReleaseUpdater(
                transport = http,
                files = OkHttpFileDownloader(downloads),
                token = { settings.current.githubToken },
                downloadDir = File(app.cacheDir, "updates"),
            ),
            installer = AndroidApkInstaller(app),
            installedVersion = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
        )
    }

    /** Rebuilt per turn: integrations appear as soon as their credentials are set. */
    fun tools(): ToolRegistry {
        val s = settings.current
        val list = buildList<AssistantTool> {
            addAll(deviceTools(launcher, contacts, sender, { settings.current.countryCode }, { settings.current.preferWaze }))
            if (s.homeAssistantUrl.isNotBlank() && s.homeAssistantToken.isNotBlank()) {
                add(HomeAssistTool(homeAssistant) { settings.current.language.substringBefore('-') })
                add(HomeListEntitiesTool(homeAssistant))
                add(HomeCallServiceTool(homeAssistant))
            }
            if (s.githubToken.isNotBlank()) addAll(gitHubTools(github))
            addAll(
                claudeCodeTools(
                    jeeves = jeevesTasks.takeIf { jeeves().isConfigured },
                    github = github.takeIf { s.githubToken.isNotBlank() },
                ),
            )
            if (s.perplexityKey.isNotBlank()) add(WebSearchTool(http) { PerplexityConfig(settings.current.perplexityKey) })
        }
        return ToolRegistry(list)
    }

    fun promptContext() = PromptContext(
        now = ZonedDateTime.now(),
        locale = Locale.forLanguageTag(settings.current.language),
        deviceLocked = keyguard.isKeyguardLocked,
        voiceReplies = settings.current.voiceReplies,
        userName = settings.current.userName,
    )

    fun newController(scope: CoroutineScope) = AssistantController(
        scope = scope,
        llm = llm,
        tools = ::tools,
        memory = memory,
        speechIn = speechInput,
        speechOut = speechOutput.also { it.setLanguage(settings.current.language) },
        settings = { settings.current },
        promptContext = ::promptContext,
        host = host,
        hasMicPermission = {
            app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        },
    )
}
