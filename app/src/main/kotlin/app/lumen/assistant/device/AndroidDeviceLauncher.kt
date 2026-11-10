package app.lumen.assistant.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.lumen.core.tools.device.DeviceLauncher
import app.lumen.core.tools.device.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidDeviceLauncher(
    private val context: Context,
    private val host: AssistantHost,
) : DeviceLauncher {
    private val pm: PackageManager = context.packageManager

    override suspend fun installedApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
    }

    override suspend fun launchApp(packageName: String): Boolean {
        val intent = pm.getLaunchIntentForPackage(packageName) ?: return false
        return start(intent)
    }

    override suspend fun openUri(uri: String, packageName: String?): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply { packageName?.let(::setPackage) }
        if (intent.resolveActivity(pm) == null) return false
        return start(intent)
    }

    fun start(intent: Intent): Boolean = withHost { it.startExternal(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private inline fun withHost(block: (HostWindow) -> Unit): Boolean {
        val window = host.current ?: return false
        block(window)
        host.launchedExternal = true
        return true
    }
}
