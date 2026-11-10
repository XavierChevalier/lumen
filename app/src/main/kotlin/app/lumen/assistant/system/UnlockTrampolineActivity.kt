package app.lumen.assistant.system

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.IntentCompat

/**
 * Invisible, shown over the lock screen: asks for unlock (fingerprint/face) then starts the
 * target. Lets "mets le GPS pour Grenoble" work straight from the locked phone.
 */
class UnlockTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = IntentCompat.getParcelableExtra(intent, EXTRA_TARGET, Intent::class.java) ?: return finish()
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            launch(target)
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = launch(target)

                override fun onDismissCancelled() = finish()

                override fun onDismissError() = finish()
            },
        )
    }

    private fun launch(target: Intent) {
        runCatching { startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        finish()
    }

    companion object {
        private const val EXTRA_TARGET = "target"

        fun wrap(context: Context, target: Intent): Intent =
            Intent(context, UnlockTrampolineActivity::class.java)
                .putExtra(EXTRA_TARGET, target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun wrapIfLocked(context: Context, target: Intent): Intent =
            if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) wrap(context, target) else target
    }
}
