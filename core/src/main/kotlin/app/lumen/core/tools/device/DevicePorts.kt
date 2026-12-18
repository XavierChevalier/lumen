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

/** [byNumber] is false where the app only takes the text and the user picks the conversation. */
enum class MessageChannel(val id: String, val label: String, val byNumber: Boolean = true) {
    SMS("sms", "SMS"),
    WHATSAPP("whatsapp", "WhatsApp"),
    SIGNAL("signal", "Signal"),
    TELEGRAM("telegram", "Telegram", byNumber = false),
    MESSENGER("messenger", "Messenger", byNumber = false),
    ;

    companion object {
        /** SMS when none is given; null for a channel Lumen does not have, never a silent SMS. */
        fun from(id: String?): MessageChannel? =
            if (id.isNullOrBlank()) SMS else entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}

sealed interface SendResult {
    data object Sent : SendResult

    /** App opened with the draft; the user (or the accessibility auto-send) finishes. */
    data class Drafted(val note: String) : SendResult

    data class Failed(val reason: String) : SendResult
}

interface MessageSender {
    /** [phoneE164] is "+33612345678", or a short code ("36179") as dialled. */
    suspend fun send(channel: MessageChannel, phoneE164: String?, text: String): SendResult
}
