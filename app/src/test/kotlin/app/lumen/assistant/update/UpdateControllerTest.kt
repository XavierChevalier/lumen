package app.lumen.assistant.update

import app.lumen.core.update.AppUpdater
import app.lumen.core.update.AppVersion
import app.lumen.core.update.AvailableUpdate
import app.lumen.core.update.ReleaseAsset
import app.lumen.core.update.UpdateCheck
import app.lumen.core.update.UpdateDownload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateControllerTest {
    private val update = AvailableUpdate(
        version = AppVersion(0, 2, 0),
        notes = emptyList(),
        apk = ReleaseAsset("lumen-0.2.0.apk", "https://github.test/lumen-0.2.0.apk", 4096),
        checksum = ReleaseAsset("lumen-0.2.0.apk.sha256", "https://github.test/lumen-0.2.0.apk.sha256", 82),
    )
    private val apk = File("updates/lumen-0.2.0.apk")

    /** Answers what the test scripted; a download waits for [finishDownload] when it is set. */
    private class FakeUpdater(var answer: UpdateCheck) : AppUpdater {
        val checkedVersions = mutableListOf<String>()
        var downloads = 0
        var checking: CompletableDeferred<Unit>? = null
        var finishDownload: CompletableDeferred<UpdateDownload>? = null
        var downloaded: UpdateDownload = UpdateDownload.Failed("not scripted")
        var reportProgress: (Float) -> Unit = {}

        override suspend fun check(installedVersion: String): UpdateCheck {
            checkedVersions += installedVersion
            checking?.await()
            return answer
        }

        override suspend fun download(update: AvailableUpdate, onProgress: (Float) -> Unit): UpdateDownload {
            downloads++
            reportProgress = onProgress
            return finishDownload?.await() ?: downloaded
        }
    }

    private class FakeInstaller(var allowed: Boolean = true) : ApkInstaller {
        val installed = mutableListOf<File>()
        var permissionRequests = 0
        var failure: RuntimeException? = null

        override fun isAllowed() = allowed

        override fun requestPermission() {
            permissionRequests++
        }

        override fun install(apk: File) {
            failure?.let { throw it }
            installed += apk
        }
    }

    private val updater = FakeUpdater(UpdateCheck.Available(update))
    private val installer = FakeInstaller()

    private fun TestScope.controller() = UpdateController(backgroundScope, updater, installer, installedVersion = "0.1.0")

    private fun test(body: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = body)

    @Test
    fun `a check says so while it runs, then shows the newer release`() = test {
        updater.checking = CompletableDeferred()
        val controller = controller()

        controller.check()
        assertEquals(UpdateUiState.Checking, controller.state.value)
        updater.checking!!.complete(Unit)

        assertEquals(UpdateUiState.Available(update), controller.state.value)
        assertEquals(listOf("0.1.0"), updater.checkedVersions)
    }

    @Test
    fun `each answer of a check has its own state`() = test {
        val controller = controller()

        updater.answer = UpdateCheck.UpToDate
        controller.check()
        assertEquals(UpdateUiState.UpToDate, controller.state.value)

        updater.answer = UpdateCheck.Unavailable("GitHub est injoignable")
        controller.check()
        assertEquals(UpdateUiState.Unavailable("GitHub est injoignable"), controller.state.value)

        updater.answer = UpdateCheck.Available(update)
        controller.check()
        assertEquals(UpdateUiState.Available(update), controller.state.value)
    }

    @Test
    fun `nothing is downloaded until the user asks`() = test {
        controller().check()

        assertEquals(0, updater.downloads)
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `installing downloads with progress, then hands the APK to the system installer`() = test {
        updater.finishDownload = CompletableDeferred()
        val controller = controller().apply { check() }

        controller.install()
        assertEquals(UpdateUiState.Downloading(update, progress = null), controller.state.value)
        updater.reportProgress(0.42f)
        assertEquals(UpdateUiState.Downloading(update, progress = 0.42f), controller.state.value)
        assertTrue(installer.installed.isEmpty())
        updater.finishDownload!!.complete(UpdateDownload.Ready(apk))

        assertEquals(listOf(apk), installer.installed)
        assertEquals(UpdateUiState.Available(update), controller.state.value)
    }

    @Test
    fun `a failed download installs nothing and says why next to the update`() = test {
        updater.downloaded = UpdateDownload.Failed("somme de contrôle : installation refusée")
        val controller = controller().apply { check() }

        controller.install()

        assertEquals(UpdateUiState.Available(update, "somme de contrôle : installation refusée"), controller.state.value)
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `cancelling a download comes back to the update without installing`() = test {
        updater.finishDownload = CompletableDeferred()
        val controller = controller().apply { check() }
        controller.install()

        controller.cancelDownload()
        updater.reportProgress(0.9f)

        assertEquals(UpdateUiState.Available(update), controller.state.value)
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `taps during a download do not start another download or a check`() = test {
        updater.finishDownload = CompletableDeferred()
        val controller = controller().apply { check() }
        controller.install()

        controller.install()
        controller.check()

        assertEquals(1, updater.downloads)
        assertEquals(1, updater.checkedVersions.size)
        assertIs<UpdateUiState.Downloading>(controller.state.value)
    }

    @Test
    fun `when Lumen may not install apps yet, the user is sent to the setting and the next tap installs`() = test {
        installer.allowed = false
        updater.downloaded = UpdateDownload.Ready(apk)
        val controller = controller().apply { check() }

        controller.install()

        assertEquals(1, installer.permissionRequests)
        assertTrue(installer.installed.isEmpty())
        val notice = assertIs<UpdateUiState.Available>(controller.state.value).notice.orEmpty()
        assertTrue("Autorise Lumen à installer des applications" in notice, notice)

        installer.allowed = true
        controller.install()

        assertEquals(listOf(apk), installer.installed)
        assertEquals(UpdateUiState.Available(update), controller.state.value)
        assertEquals(1, installer.permissionRequests)
    }

    @Test
    fun `an installer that cannot be opened is reported, not a crash`() = test {
        installer.failure = IllegalStateException("No Activity found to handle Intent")
        updater.downloaded = UpdateDownload.Ready(apk)
        val controller = controller().apply { check() }

        controller.install()

        val notice = assertIs<UpdateUiState.Available>(controller.state.value).notice.orEmpty()
        assertTrue("Impossible d'ouvrir l'installateur Android (No Activity found to handle Intent)" in notice, notice)
    }

    @Test
    fun `without an update there is nothing to install`() = test {
        updater.answer = UpdateCheck.UpToDate
        val controller = controller().apply { check() }

        controller.install()

        assertEquals(0, updater.downloads)
        assertEquals(UpdateUiState.UpToDate, controller.state.value)
    }
}
