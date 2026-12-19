package app.lumen.core.tools

import app.lumen.core.agent.AssistantTool
import app.lumen.core.agent.Sensitivity
import app.lumen.core.agent.ToolRegistry
import app.lumen.core.jeeves.JeevesConfig
import app.lumen.core.testing.FakeHttpTransport
import app.lumen.core.tools.code.JeevesTasks
import app.lumen.core.tools.code.claudeCodeTools
import app.lumen.core.tools.device.Contact
import app.lumen.core.tools.device.ContactDirectory
import app.lumen.core.tools.device.DeviceLauncher
import app.lumen.core.tools.device.InstalledApp
import app.lumen.core.tools.device.MessageChannel
import app.lumen.core.tools.device.MessageSender
import app.lumen.core.tools.device.SendResult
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Which tools may act without asking the user: a new tool has to be placed on one side on purpose. */
class ConfirmationPolicyTest {
    private val transport = FakeHttpTransport()
    private val home = HomeAssistantClient(transport) { HomeAssistantConfig("http://ha.local:8123", "tok") }

    private val launcher = object : DeviceLauncher {
        override suspend fun installedApps() = emptyList<InstalledApp>()

        override suspend fun launchApp(packageName: String) = true

        override suspend fun openUri(uri: String, packageName: String?) = true
    }
    private val contacts = object : ContactDirectory {
        override suspend fun search(name: String) = emptyList<Contact>()
    }
    private val sender = object : MessageSender {
        override suspend fun send(channel: MessageChannel, phoneE164: String?, text: String) = SendResult.Sent
    }

    private val everyTool: List<AssistantTool> =
        deviceTools(launcher, contacts, sender, { "33" }, { false }) +
            listOf(HomeAssistTool(home) { "fr" }, HomeListEntitiesTool(home), HomeCallServiceTool(home)) +
            gitHubTools(GitHubClient(transport, { "ghp_x" })) +
            claudeCodeTools(JeevesTasks(transport) { JeevesConfig("https://jeeves.test", "jeton") }, github = null) +
            WebSearchTool(transport) { PerplexityConfig("pplx") }

    @Test
    fun `only reading, opening and asking Assist can run without a confirmation`() {
        val unconfirmed = everyTool
            .filter { it.sensitivity(JsonObject(emptyMap())) == Sensitivity.SAFE }
            .map { it.spec.name }
            .toSet()
        assertEquals(
            setOf(
                "open_app",
                "navigate_to",
                "open_url",
                "home_assist",
                "home_list_entities",
                "github_list_repos",
                "claude_code_task_status",
                "web_search",
            ),
            unconfirmed,
        )
    }

    @ParameterizedTest
    @CsvSource(
        "open_app, name, Spotify",
        "navigate_to, destination, Grenoble",
        "open_url, url, https://example.org/a",
        "send_message, recipient, Marie",
        "home_assist, text, éteins le salon",
        "home_list_entities, query, salon",
        "home_call_service, entity_id, lock.entree",
        "github_create_repo, name, lumen-web",
        "github_create_branch, branch, feat",
        "github_create_pull_request, title, Mode sombre",
        "claude_code_task, instruction, Ajoute un mode sombre",
        "github_api, path, repos/x/r/pulls/3/merge",
        "web_search, query, météo Grenoble",
    )
    fun `the label shown and read before an action names what it is about`(tool: String, parameter: String, value: String) {
        val label = ToolRegistry(everyTool).find(tool)!!.describe(JsonObject(mapOf(parameter to JsonPrimitive(value))))
        assertTrue(label.contains(value), label)
    }

    @Test
    fun `two tools cannot share a name`() {
        assertFailsWith<IllegalArgumentException> { ToolRegistry(everyTool + HomeListEntitiesTool(home)) }
        assertEquals(everyTool.size, ToolRegistry(everyTool).specs.size)
    }
}
