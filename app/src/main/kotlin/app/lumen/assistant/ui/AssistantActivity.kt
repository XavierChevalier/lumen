package app.lumen.assistant.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import app.lumen.assistant.container
import app.lumen.assistant.device.HostWindow
import app.lumen.assistant.system.UnlockTrampolineActivity
import app.lumen.assistant.ui.theme.LumenTheme

@Composable
fun AssistantRoot(controller: AssistantController, onDismiss: () -> Unit) {
    val state by controller.state.collectAsState()
    LumenTheme(forceDark = true) { AssistantScreen(state, controller, onDismiss) }
}

/** Fallback host: ACTION_ASSIST when Lumen isn't the system assistant, or manual launch. */
class AssistantActivity : ComponentActivity(), HostWindow {
    private lateinit var controller: AssistantController

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        controller = container.newController(lifecycleScope)
        container.host.attach(this)
        setContent { AssistantRoot(controller, onDismiss = ::finish) }
        controller.onShown()
    }

    override fun onResume() {
        super.onResume()
        container.host.attach(this)
    }

    override fun onDestroy() {
        controller.dispose()
        container.host.detach(this)
        super.onDestroy()
    }

    override fun startExternal(intent: Intent) {
        startActivity(UnlockTrampolineActivity.wrapIfLocked(this, intent))
    }

    override fun dismiss() = finish()

    @Suppress("DEPRECATION") // overrideActivityTransition is API 34+, minSdk is 31.
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0) // the Compose exit animation already ran
    }
}
