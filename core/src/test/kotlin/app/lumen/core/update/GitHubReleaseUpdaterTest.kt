package app.lumen.core.update

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport
import app.lumen.core.testing.FakeFileDownloader
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GitHubReleaseUpdaterTest {
    @TempDir
    lateinit var dir: File

    private val transport = FakeHttpTransport()
    private val files = FakeFileDownloader()
    private var token = ""
    private val updater by lazy { GitHubReleaseUpdater(transport, files, { token }, dir) }

    private val apkBytes = ByteArray(4096) { (it % 251).toByte() }
    private val update = AvailableUpdate(
        version = AppVersion(0, 2, 0),
        notes = emptyList(),
        apk = ReleaseAsset("lumen-0.2.0.apk", "$DOWNLOADS/v0.2.0/lumen-0.2.0.apk", apkBytes.size.toLong()),
        checksum = ReleaseAsset("lumen-0.2.0.apk.sha256", "$DOWNLOADS/v0.2.0/lumen-0.2.0.apk.sha256", 82),
    )

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun release(tag: String, body: String = "", assets: String = assets(tag.removePrefix("v"))) =
        """{"tag_name":"$tag","name":"$tag","body":"$body","draft":false,"assets":$assets}"""

    // Shape of the real answer for v0.1.1, trimmed.
    private fun assets(version: String) = """[
        {"url":"https://api.github.com/repos/XavierChevalier/lumen/releases/assets/898239642","id":898239642,
         "name":"lumen-$version.apk","content_type":"application/vnd.android.package-archive","state":"uploaded",
         "size":4096,"digest":"sha256:12a3f1cdca0fd1b0e034a43917bc37607a532a07b071310d4afc87fa38a39819",
         "browser_download_url":"$DOWNLOADS/v$version/lumen-$version.apk"},
        {"url":"https://api.github.com/repos/XavierChevalier/lumen/releases/assets/898239643","id":898239643,
         "name":"lumen-$version.apk.sha256","content_type":"application/octet-stream","state":"uploaded",
         "size":82,"digest":"sha256:723702720c25ed7b7b9da166fbbe42fe797bf8c50f58acf73bf54dc6d15b8c34",
         "browser_download_url":"$DOWNLOADS/v$version/lumen-$version.apk.sha256"}
    ]"""

    private fun latestIs(json: String, code: Int = 200) = transport.on("GET", "/releases/latest", code, json)

    private fun publishedChecksum(text: String) = transport.on("GET", "/lumen-0.2.0.apk.sha256", body = text)

    // ── check ────────────────────────────────────────────────────────────────

    @Test
    fun `a newer release is offered with its notes and its APK`() = runTest {
        latestIs(release("v0.2.0", body = """### Features\n\n* say hello ([#3](https://github.com/x/y/issues/3))"""))

        val check = updater.check(installedVersion = "0.1.0")

        assertEquals(
            UpdateCheck.Available(update.copy(notes = listOf(ReleaseNotesSection("Nouveautés", listOf("say hello"))))),
            check,
        )
        val request = transport.requests.single()
        assertEquals("https://api.github.com/repos/XavierChevalier/lumen/releases/latest", request.url)
        assertEquals("application/vnd.github+json", request.headers["Accept"])
    }

    @Test
    fun `the check needs no token and uses the one of the GitHub tools when there is one`() = runTest {
        latestIs(release("v0.2.0"))

        token = " "
        assertIs<UpdateCheck.Available>(updater.check("0.1.0"))
        token = "github_pat_x"
        assertIs<UpdateCheck.Available>(updater.check("0.1.0"))

        assertEquals(listOf(null, "Bearer github_pat_x"), transport.requests.map { it.headers["Authorization"] })
    }

    @ParameterizedTest
    @CsvSource("v0.10.0, 0.9.2", "v1.0.0, 0.99.99", "0.2.1, 0.2.0")
    fun `a release with a higher number is newer`(tag: String, installed: String) = runTest {
        latestIs(release(tag))

        assertIs<UpdateCheck.Available>(updater.check(installed))
    }

    @ParameterizedTest
    @CsvSource("v0.2.0, 0.2.0", "v0.9.2, 0.10.0", "v0.2.0, 1.0.0")
    fun `the installed version or an older release is up to date`(tag: String, installed: String) = runTest {
        latestIs(release(tag))

        assertEquals(UpdateCheck.UpToDate, updater.check(installed))
    }

    @ParameterizedTest
    @ValueSource(strings = ["nightly", "v2", "v1.2.3-rc1", ""])
    fun `a release with a malformed tag is not an update`(tag: String) = runTest {
        latestIs(release(tag))

        assertEquals(UpdateCheck.UpToDate, updater.check("0.1.0"))
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            """403 | {"message":"API rate limit exceeded for 203.0.113.7. (But here's the good news: …)"}""",
            """429 | {"message":"You have exceeded a secondary rate limit."}""",
        ],
    )
    fun `too many anonymous requests is a short message`(code: Int, body: String) = runTest {
        latestIs(body, code)

        assertEquals(
            UpdateCheck.Unavailable("Trop de demandes à GitHub pour l'instant : réessaie dans une heure."),
            updater.check("0.1.0"),
        )
    }

    @Test
    fun `a token GitHub refuses says where to fix it`() = runTest {
        token = "github_pat_expired"
        latestIs("""{"message":"Bad credentials"}""", 401)

        assertEquals(
            UpdateCheck.Unavailable("GitHub refuse le token (401) : corrige-le ou efface-le dans Réglages › Code."),
            updater.check("0.1.0"),
        )
    }

    @Test
    fun `a repository without a release yet says so`() = runTest {
        latestIs("""{"message":"Not Found"}""", 404)

        assertEquals(
            UpdateCheck.Unavailable("Aucune release publiée sur XavierChevalier/lumen (404)."),
            updater.check("0.1.0"),
        )
    }

    @Test
    fun `any other refusal is reported with its status`() = runTest {
        latestIs("""{"message":"Repository access blocked"}""", 403)

        assertEquals(UpdateCheck.Unavailable("GitHub a répondu 403. Réessaie plus tard."), updater.check("0.1.0"))
    }

    @Test
    fun `no network is an answer, not a crash`() = runTest {
        val offline = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse = throw IOException("no route to host")

            override suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit) = Unit
        }

        val check = GitHubReleaseUpdater(offline, files, { token }, dir).check("0.1.0")

        assertEquals(UpdateCheck.Unavailable("GitHub est injoignable : vérifie la connexion."), check)
    }

    @Test
    fun `an answer that is not a release is reported`() = runTest {
        latestIs("<html>captive portal</html>")

        assertIs<UpdateCheck.Unavailable>(updater.check("0.1.0"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "[]",
            """[{"name":"lumen-0.2.0.apk","size":4096,"browser_download_url":"https://github.test/lumen-0.2.0.apk"}]""",
            """[{"name":"lumen-0.2.0.apk","size":4096},{"name":"lumen-0.2.0.apk.sha256","size":82}]""",
            """[{"name":"../lumen-0.2.0.apk","size":4096,"browser_download_url":"https://github.test/lumen-0.2.0.apk"},
                {"name":"../lumen-0.2.0.apk.sha256","size":82,"browser_download_url":"https://github.test/sha256"}]""",
        ],
    )
    fun `a release without its APK and checksum has nothing to install`(assets: String) = runTest {
        latestIs(release("v0.2.0", assets = assets))

        assertEquals(UpdateCheck.UpToDate, updater.check("0.1.0"))
    }

    @Test
    fun `another repository can be followed`() = runTest {
        transport.on("GET", "https://ghe.test/api/repos/someone/fork/releases/latest", body = release("v0.2.0"))
        val fork = GitHubReleaseUpdater(transport, files, { token }, dir, "someone", "fork", "https://ghe.test/api")

        assertIs<UpdateCheck.Available>(fork.check("0.1.0"))
    }

    // ── download ─────────────────────────────────────────────────────────────

    @Test
    fun `the APK comes from the release's public download and is checked against the published checksum`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes
        val progress = mutableListOf<Float>()

        val download = updater.download(update) { progress += it }

        val apk = assertIs<UpdateDownload.Ready>(download).apk
        assertEquals(File(dir, "lumen-0.2.0.apk"), apk)
        assertContentEquals(apkBytes, apk.readBytes())
        assertEquals(listOf(0.5f, 1f), progress)
        assertEquals(listOf("$DOWNLOADS/v0.2.0/lumen-0.2.0.apk"), files.urls)
    }

    @Test
    fun `the token never goes with a download`() = runTest {
        token = "github_pat_x"
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes

        updater.download(update) { }

        val checksumRequest = transport.requests.single()
        assertEquals("$DOWNLOADS/v0.2.0/lumen-0.2.0.apk.sha256", checksumRequest.url)
        assertEquals(emptyMap(), checksumRequest.headers)
    }

    @Test
    fun `a file that does not match the published checksum is refused and deleted`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes.copyOf().also { it[100] = 0x7f }

        val download = assertIs<UpdateDownload.Failed>(updater.download(update) { })

        assertTrue("installation refusée" in download.message, download.message)
        assertEquals(emptyList(), dir.list().orEmpty().toList())
    }

    @Test
    fun `an unreadable checksum refuses the install before downloading anything`() = runTest {
        publishedChecksum("<html>Not Found</html>")

        val download = assertIs<UpdateDownload.Failed>(updater.download(update) { })

        assertTrue("installation refusée" in download.message, download.message)
        assertTrue(files.urls.isEmpty())
    }

    @Test
    fun `an uppercase checksum is the same checksum`() = runTest {
        publishedChecksum(sha256(apkBytes).uppercase())
        files.content = apkBytes

        assertIs<UpdateDownload.Ready>(updater.download(update) { })
    }

    @Test
    fun `an intact APK already downloaded is not downloaded again`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes
        updater.download(update) { }

        val again = updater.download(update) { }

        assertEquals(UpdateDownload.Ready(File(dir, "lumen-0.2.0.apk")), again)
        assertEquals(1, files.urls.size)
    }

    @Test
    fun `a damaged APK already downloaded is replaced`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes
        File(dir, "lumen-0.2.0.apk").writeText("half of an APK")

        val apk = assertIs<UpdateDownload.Ready>(updater.download(update) { }).apk

        assertContentEquals(apkBytes, apk.readBytes())
    }

    @Test
    fun `downloading a version deletes the older downloads`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.content = apkBytes
        File(dir, "lumen-0.1.0.apk").writeText("old")
        File(dir, "lumen-0.1.1.apk.part").writeText("interrupted")

        updater.download(update) { }

        assertEquals(listOf("lumen-0.2.0.apk"), dir.list().orEmpty().toList())
    }

    @Test
    fun `once up to date the downloaded APK is deleted`() = runTest {
        latestIs(release("v0.2.0"))
        File(dir, "lumen-0.2.0.apk").writeText("installed since")

        updater.check(installedVersion = "0.2.0")

        assertEquals(emptyList(), dir.list().orEmpty().toList())
    }

    @Test
    fun `a cancelled download leaves no partial file`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.behaviour = { target ->
            target.writeBytes(apkBytes.copyOfRange(0, 1000))
            awaitCancellation()
        }
        val download = launch(start = CoroutineStart.UNDISPATCHED) { updater.download(update) { } }
        assertEquals(listOf("lumen-0.2.0.apk.part"), dir.list().orEmpty().toList())

        download.cancelAndJoin()

        assertEquals(emptyList(), dir.list().orEmpty().toList())
    }

    @Test
    fun `a download GitHub refuses is reported with its status`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.behaviour = { throw HttpException(503, "Service Unavailable") }

        val download = updater.download(update) { }

        assertEquals(UpdateDownload.Failed("GitHub a refusé le téléchargement (503). Réessaie plus tard."), download)
    }

    @Test
    fun `a checksum GitHub does not serve refuses the install before downloading anything`() = runTest {
        transport.on("GET", "/lumen-0.2.0.apk.sha256", 404, "Not Found")

        val download = updater.download(update) { }

        assertEquals(UpdateDownload.Failed("GitHub a refusé le téléchargement (404). Réessaie plus tard."), download)
        assertTrue(files.urls.isEmpty())
    }

    @Test
    fun `a connection lost during the download is reported and leaves nothing behind`() = runTest {
        publishedChecksum("${sha256(apkBytes)}  lumen-0.2.0.apk\n")
        files.behaviour = { target ->
            target.writeBytes(apkBytes.copyOfRange(0, 1000))
            throw IOException("unexpected end of stream")
        }

        val download = updater.download(update) { }

        assertEquals(UpdateDownload.Failed("Téléchargement interrompu : vérifie la connexion et réessaie."), download)
        assertEquals(emptyList(), dir.list().orEmpty().toList())
    }

    private companion object {
        const val DOWNLOADS = "https://github.com/XavierChevalier/lumen/releases/download"
    }
}
