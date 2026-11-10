package app.lumen.assistant.device

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Armed for one package for [ARM_WINDOW_MS] right after Lumen opens a prefilled chat.
 * Clicks the send button once, then disarms. Idle otherwise.
 */
class AutoSendAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val target = armed ?: return
        if (SystemClock.elapsedRealtime() > target.expiresAt) {
            disarm()
            return
        }
        if (event.packageName?.toString() != target.packageName) return
        val root = rootInActiveWindow ?: return
        val button = findSendButton(root, target.packageName) ?: return
        if (clickable(button)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) disarm()
    }

    override fun onInterrupt() = Unit

    private fun findSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        SEND_IDS[pkg].orEmpty().forEach { id ->
            root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser && it.isEnabled }
                ?.let { return it }
        }
        return findByDescription(root, depth = 0)
    }

    private fun findByDescription(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > MAX_DEPTH) return null
        val desc = node.contentDescription?.toString()?.trim()?.lowercase()
        if (desc != null && desc in SEND_LABELS && node.isVisibleToUser && node.isEnabled) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findByDescription(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        return current
    }

    private data class Arm(val packageName: String, val expiresAt: Long)

    companion object {
        private const val ARM_WINDOW_MS = 30_000L // includes the time to unlock from the lock screen
        private const val MAX_DEPTH = 30

        // Speculative ids (apps change them); the content-description fallback covers the rest.
        private val SEND_IDS = mapOf(
            "com.whatsapp" to listOf("com.whatsapp:id/send"),
            "com.whatsapp.w4b" to listOf("com.whatsapp.w4b:id/send"),
            "org.thoughtcrime.securesms" to listOf("org.thoughtcrime.securesms:id/conversation_input_send_button"),
        )
        private val SEND_LABELS = setOf("envoyer", "send", "envoyer le message", "send message")

        @Volatile
        private var armed: Arm? = null

        fun arm(packageName: String) {
            armed = Arm(packageName, SystemClock.elapsedRealtime() + ARM_WINDOW_MS)
        }

        fun disarm() {
            armed = null
        }

        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, AutoSendAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabled?.split(':')?.any { it.equals(me, ignoreCase = true) } == true
        }
    }
}
