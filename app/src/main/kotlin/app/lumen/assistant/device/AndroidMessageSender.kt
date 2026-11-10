package app.lumen.assistant.device

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import app.lumen.core.tools.device.MessageChannel
import app.lumen.core.tools.device.MessageSender
import app.lumen.core.tools.device.SendResult

/**
 * SMS is sent silently through SmsManager. Third-party messengers have no public "send" API:
 * we open the chat prefilled and, if enabled, [AutoSendAccessibilityService] taps Send.
 */
class AndroidMessageSender(
    private val context: Context,
    private val launcher: AndroidDeviceLauncher,
    private val autoSendEnabled: () -> Boolean,
) : MessageSender {
    override suspend fun send(channel: MessageChannel, phoneE164: String?, text: String): SendResult =
        when (channel) {
            MessageChannel.SMS -> sms(phoneE164, text)
            MessageChannel.WHATSAPP -> whatsapp(phoneE164, text)
            MessageChannel.SIGNAL -> signal(phoneE164, text)
            MessageChannel.TELEGRAM -> share(TELEGRAM, text, "Telegram")
            MessageChannel.MESSENGER -> share(MESSENGER, text, "Messenger")
        }

    private fun sms(phone: String?, text: String): SendResult {
        phone ?: return SendResult.Failed("Numéro manquant.")
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return SendResult.Failed("Permission SMS non accordée — ouvre Lumen pour l'activer.")
        }
        val sms = context.getSystemService(SmsManager::class.java)
        sms.sendMultipartTextMessage(phone, null, sms.divideMessage(text), null, null)
        return SendResult.Sent
    }

    private fun whatsapp(phone: String?, text: String): SendResult {
        phone ?: return SendResult.Failed("Numéro manquant.")
        val pkg = listOf(WHATSAPP, WHATSAPP_BUSINESS).firstOrNull(::isInstalled)
            ?: return SendResult.Failed("WhatsApp n'est pas installé.")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=${phone.trimStart('+')}&text=${Uri.encode(text)}")
        return openPrefilled(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg), pkg, "WhatsApp")
    }

    private fun signal(phone: String?, text: String): SendResult {
        phone ?: return SendResult.Failed("Numéro manquant.")
        if (!isInstalled(SIGNAL)) return SendResult.Failed("Signal n'est pas installé.")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone"))
            .setPackage(SIGNAL)
            .putExtra("sms_body", text)
            .putExtra(Intent.EXTRA_TEXT, text)
        return openPrefilled(intent, SIGNAL, "Signal")
    }

    /** No deep link to a chat by phone with prefilled text: open the app's share target. */
    private fun share(pkg: String, text: String, label: String): SendResult {
        if (!isInstalled(pkg)) return SendResult.Failed("$label n'est pas installé.")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(pkg).putExtra(Intent.EXTRA_TEXT, text)
        if (!launcher.start(intent)) return SendResult.Failed("Impossible d'ouvrir $label.")
        return SendResult.Drafted("$label ouvert avec le message : l'utilisateur choisit la conversation et envoie.")
    }

    private fun openPrefilled(intent: Intent, pkg: String, label: String): SendResult {
        val armed = autoSendEnabled() && AutoSendAccessibilityService.isEnabled(context)
        if (armed) AutoSendAccessibilityService.arm(pkg)
        if (!launcher.start(intent)) {
            AutoSendAccessibilityService.disarm()
            return SendResult.Failed("Impossible d'ouvrir $label.")
        }
        return if (armed) {
            SendResult.Drafted("$label ouvert, envoi automatique en cours.")
        } else {
            SendResult.Drafted("$label ouvert avec le message prêt : il reste à appuyer sur Envoyer.")
        }
    }

    @Suppress("DEPRECATION") // PackageInfoFlags overload is API 33+, minSdk is 31.
    private fun isInstalled(pkg: String) = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private companion object {
        const val WHATSAPP = "com.whatsapp"
        const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        const val SIGNAL = "org.thoughtcrime.securesms"
        const val TELEGRAM = "org.telegram.messenger"
        const val MESSENGER = "com.facebook.orca"
    }
}
