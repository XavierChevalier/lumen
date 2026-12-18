package app.lumen.core.update

import java.io.File

/** A file attached to a release; [url] is its public download address. */
data class ReleaseAsset(val name: String, val url: String, val size: Long)

data class AvailableUpdate(
    val version: AppVersion,
    val notes: List<ReleaseNotesSection>,
    val apk: ReleaseAsset,
    val checksum: ReleaseAsset,
)

sealed interface UpdateCheck {
    data object UpToDate : UpdateCheck

    data class Available(val update: AvailableUpdate) : UpdateCheck

    /** GitHub could not be reached or refused: [message] tells the user why, and what to fix if anything. */
    data class Unavailable(val message: String) : UpdateCheck
}

sealed interface UpdateDownload {
    /** [apk] matches the checksum published with the release. */
    data class Ready(val apk: File) : UpdateDownload

    data class Failed(val message: String) : UpdateDownload
}

/** Finds and fetches the next version of the app. Nothing runs unless asked: no polling, no auto-update. */
interface AppUpdater {
    suspend fun check(installedVersion: String): UpdateCheck

    /** [onProgress] receives the downloaded fraction (0..1), possibly from another thread. */
    suspend fun download(update: AvailableUpdate, onProgress: (Float) -> Unit): UpdateDownload
}

/**
 * Port for binary downloads, which [app.lumen.core.http.HttpTransport] (strings only) cannot do.
 * Implementations follow redirects, stream the body to [target], abort on coroutine cancellation and
 * throw [app.lumen.core.http.HttpException] on non-2xx. No header on purpose: public files only.
 */
fun interface FileDownloader {
    suspend fun download(url: String, target: File, onProgress: (bytesReceived: Long) -> Unit)
}
