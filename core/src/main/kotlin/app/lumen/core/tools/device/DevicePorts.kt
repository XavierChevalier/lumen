package app.lumen.core.tools.device

data class InstalledApp(val label: String, val packageName: String)

/** Port implemented by Android (PackageManager + Intents). */
interface DeviceLauncher {
    suspend fun installedApps(): List<InstalledApp>

    suspend fun launchApp(packageName: String): Boolean

    /** Opens a URI, optionally pinned to a package. Returns false if nothing can handle it. */
    suspend fun openUri(uri: String, packageName: String? = null): Boolean
}

data class Contact(val name: String, val phones: List<String>)

interface ContactDirectory {
    suspend fun search(name: String): List<Contact>
}

enum class MessageChannel(val id: String, val label: String) {
    SMS("sms", "SMS"),
    WHATSAPP("whatsapp", "WhatsApp"),
    SIGNAL("signal", "Signal"),
    TELEGRAM("telegram", "Telegram"),
    MESSENGER("messenger", "Messenger"),
    ;

    companion object {
        fun from(id: String?): MessageChannel =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: SMS
    }
}

sealed interface SendResult {
    data object Sent : SendResult

    /** App opened with the draft; the user (or the accessibility auto-send) finishes. */
    data class Drafted(val note: String) : SendResult

    data class Failed(val reason: String) : SendResult
}

interface MessageSender {
    suspend fun send(channel: MessageChannel, phoneE164: String?, text: String): SendResult
}
