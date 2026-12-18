package app.lumen.assistant.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.lumen.assistant.R
import java.io.File

/** Shares only what `res/xml/update_paths.xml` lists: the folder of the downloaded APK. */
class UpdateFileProvider : FileProvider(R.xml.update_paths)

/**
 * Hands an APK to the system installer, which asks the user to confirm. [context] is the application:
 * the screens open in their own task and "back" returns to Lumen.
 */
class AndroidApkInstaller(private val context: Context) : ApkInstaller {
    override fun isAllowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun requestPermission() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    override fun install(apk: File) {
        // The authority follows the application id (AndroidManifest.xml): debug and release do not clash.
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
