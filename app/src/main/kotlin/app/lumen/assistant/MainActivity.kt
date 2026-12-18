package app.lumen.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lumen.assistant.device.AutoSendAccessibilityService
import app.lumen.assistant.ui.AssistantActivity
import app.lumen.assistant.ui.settings.SetupStatus
import app.lumen.assistant.ui.settings.SettingsScreen
import app.lumen.assistant.ui.theme.LumenTheme

class MainActivity : ComponentActivity() {
    private var status by mutableStateOf(SetupStatus())

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val settings by container.settings.flow.collectAsStateWithLifecycle()
            val update by container.updates.state.collectAsStateWithLifecycle()
            LumenTheme {
                SettingsScreen(
                    settings = settings,
                    status = status,
                    onChange = { transform -> container.settings.update(transform) },
                    onRequestPermissions = ::requestPermissions,
                    onOpenAssistantSettings = ::openAssistantSettings,
                    onOpenAccessibility = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onTry = { startActivity(Intent(this, AssistantActivity::class.java)) },
                    installedVersion = container.updates.installedVersion,
                    update = update,
                    onCheckUpdate = container.updates::check,
                    onInstallUpdate = container.updates::install,
                    onCancelUpdate = container.updates::cancelDownload,
                )
            }
        }
        container.updates.check()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        status = SetupStatus(
            isDefaultAssistant = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT),
            micGranted = granted(Manifest.permission.RECORD_AUDIO),
            contactsGranted = granted(Manifest.permission.READ_CONTACTS),
            smsGranted = granted(Manifest.permission.SEND_SMS),
            autoSendEnabled = AutoSendAccessibilityService.isEnabled(this),
        )
    }

    private fun requestPermissions() = permissions.launch(
        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS),
    )

    /** ROLE_ASSISTANT can't be requested via RoleManager dialog: open the system picker. */
    private fun openAssistantSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        )
        candidates.firstOrNull { it.resolveActivity(packageManager) != null }?.let(::startActivity)
    }
}
