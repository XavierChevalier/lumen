package app.lumen.assistant.system

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.service.voice.VoiceInteractionSession
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import app.lumen.assistant.AppContainer
import app.lumen.assistant.device.HostWindow
import app.lumen.assistant.ui.AssistantController
import app.lumen.assistant.ui.AssistantRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/**
 * The system assistant window (side key long-press, home long-press, lock screen).
 * Renders the same Compose UI as the fallback activity, directly in the session window:
 * no activity launch → appears instantly and over the keyguard.
 */
class AssistantSession(context: Context, private val container: AppContainer) :
    VoiceInteractionSession(context), HostWindow {

    private val owner = SessionLifecycleOwner()
    private val controller = mutableStateOf<AssistantController?>(null)
    private var scope: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()
        owner.create()
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            owner.attach(decorView)
        }
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
        owner.attach(this)
        setContent {
            controller.value?.let { AssistantRoot(it, onDismiss = ::hide) }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Side key pressed again while showing: restart cleanly (one recognizer, one TTS queue).
        controller.value?.dispose()
        scope?.cancel()
        owner.show()
        val newScope = MainScope().also { scope = it }
        container.host.attach(this)
        controller.value = container.newController(newScope).also { it.onShown() }
    }

    override fun onHide() {
        controller.value?.dispose()
        controller.value = null
        scope?.cancel()
        scope = null
        container.host.detach(this)
        owner.hide()
        super.onHide()
    }

    override fun onDestroy() {
        owner.destroy()
        super.onDestroy()
    }

    override fun onBackPressed() = hide()

    override fun startExternal(intent: Intent) {
        // startAssistantActivity is allowed over the keyguard while the session is showing.
        startAssistantActivity(UnlockTrampolineActivity.wrap(context, intent))
    }

    override fun dismiss() = hide()
}
