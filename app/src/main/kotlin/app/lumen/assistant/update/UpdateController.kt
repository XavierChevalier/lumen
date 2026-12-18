package app.lumen.assistant.update

import app.lumen.core.update.AppUpdater
import app.lumen.core.update.AvailableUpdate
import app.lumen.core.update.UpdateCheck
import app.lumen.core.update.UpdateDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdateUiState {
    data object Checking : UpdateUiState

    data object UpToDate : UpdateUiState

    data class Unavailable(val message: String) : UpdateUiState

    /** [notice]: why the last attempt to install it stopped, or what the user has to do first. */
    data class Available(val update: AvailableUpdate, val notice: String? = null) : UpdateUiState

    /** [progress] is null until the first bytes arrive. */
    data class Downloading(val update: AvailableUpdate, val progress: Float? = null) : UpdateUiState
}

/** Port to the system package installer. */
interface ApkInstaller {
    /** Whether the user lets this app install apps ("install unknown apps"). */
    fun isAllowed(): Boolean

    /** Opens the system setting where the user allows it. */
    fun requestPermission()

    /** Opens the system installer on [apk]; the user confirms there. */
    fun install(apk: File)
}

/**
 * State of the "Mise à jour" section of the settings. Nothing happens on its own: [check] runs when
 * the screen opens or on a tap, [install] only on a tap. [scope] runs on the main thread.
 */
class UpdateController(
    private val scope: CoroutineScope,
    private val updater: AppUpdater,
    private val installer: ApkInstaller,
    val installedVersion: String,
) {
    private val mutableState = MutableStateFlow<UpdateUiState>(UpdateUiState.Checking)
    val state: StateFlow<UpdateUiState> = mutableState.asStateFlow()

    private var job: Job? = null

    /** Looks for a newer release, unless a check or a download is already running. */
    fun check() {
        if (job?.isActive == true) return
        job = scope.launch {
            mutableState.value = UpdateUiState.Checking
            mutableState.value = when (val check = updater.check(installedVersion)) {
                UpdateCheck.UpToDate -> UpdateUiState.UpToDate
                is UpdateCheck.Unavailable -> UpdateUiState.Unavailable(check.message)
                is UpdateCheck.Available -> UpdateUiState.Available(check.update)
            }
        }
    }

    /** Downloads the available update (instant when it is already there) and opens the system installer. */
    fun install() {
        val update = (state.value as? UpdateUiState.Available)?.update ?: return
        if (job?.isActive == true) return
        job = scope.launch {
            mutableState.value = UpdateUiState.Downloading(update)
            val notice = try {
                val download = updater.download(update) { fraction ->
                    mutableState.update { if (it is UpdateUiState.Downloading) it.copy(progress = fraction) else it }
                }
                ensureActive()
                when (download) {
                    is UpdateDownload.Failed -> download.message
                    is UpdateDownload.Ready -> handToInstaller(download.apk)
                }
            } catch (e: CancellationException) {
                mutableState.value = UpdateUiState.Available(update)
                throw e
            }
            mutableState.value = UpdateUiState.Available(update, notice)
        }
    }

    fun cancelDownload() {
        if (state.value is UpdateUiState.Downloading) job?.cancel()
    }

    /** Returns what the user should know when the installer did not open. */
    private fun handToInstaller(apk: File): String? = try {
        if (installer.isAllowed()) {
            installer.install(apk)
            null
        } else {
            // Android may restart Lumen when the setting changes: the APK stays on disk, the next tap installs it.
            installer.requestPermission()
            "Autorise Lumen à installer des applications, puis reviens toucher « Installer »."
        }
    } catch (e: RuntimeException) {
        "Impossible d'ouvrir l'installateur Android (${e.message ?: e.javaClass.simpleName})."
    }
}
