package app.lumen.assistant.device

import android.content.Intent

/** Whatever window currently shows the assistant (system session or fallback activity). */
interface HostWindow {
    /** Starts another app. Handles the lock screen (unlock prompt first). */
    fun startExternal(intent: Intent)

    fun dismiss()
}

/** Tracks the visible host so tools can launch intents from the right context. */
class AssistantHost {
    @Volatile
    var current: HostWindow? = null
        private set

    /** Set by tools when they open another app: the overlay closes once the reply is spoken. */
    @Volatile
    var launchedExternal: Boolean = false

    fun attach(window: HostWindow) {
        current = window
        launchedExternal = false
    }

    fun detach(window: HostWindow) {
        if (current === window) current = null
    }
}
