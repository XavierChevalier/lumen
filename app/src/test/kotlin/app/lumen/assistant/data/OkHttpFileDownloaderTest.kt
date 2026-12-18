package app.lumen.assistant.data

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The download adapter against real HTTP servers on localhost, redirect included. */
class OkHttpFileDownloaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val api = MockWebServer()
    private val storage = MockWebServer()
    private val client = OkHttpClient()
    private val downloader = OkHttpFileDownloader(client)
    private val apk = ByteArray(300_000) { (it % 251).toByte() }

    private val target: File
        get() = File(folder.root, "updates/lumen-0.2.0.apk.part")

    private val assetUrl: String
        get() = api.url("/XavierChevalier/lumen/releases/download/v0.2.0/lumen-0.2.0.apk").toString()

    @Before
    fun start() {
        api.start()
        // Another host than the first ("localhost"), as the storage behind GitHub's release downloads is.
        storage.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stop() {
        api.shutdown()
        storage.shutdown()
    }

    private fun redirectToStorage() {
        val signedUrl = "http://127.0.0.1:${storage.port}/signed/lumen-0.2.0.apk?sig=abc"
        api.enqueue(MockResponse().setResponseCode(302).setHeader("Location", signedUrl))
    }

    @Test
    fun `the body is streamed to the file and progress ends at its size`() = runBlocking {
        api.enqueue(MockResponse().setBody(Buffer().write(apk)))
        val progress = mutableListOf<Long>()

        downloader.download(assetUrl, target) { progress += it }

        assertContentEquals(apk, target.readBytes())
        assertEquals(apk.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
        assertEquals("GET /XavierChevalier/lumen/releases/download/v0.2.0/lumen-0.2.0.apk HTTP/1.1", api.takeRequest().requestLine)
    }

    @Test
    fun `a download that redirects to another host is followed`() = runBlocking {
        redirectToStorage()
        storage.enqueue(MockResponse().setBody(Buffer().write(apk)))

        downloader.download(assetUrl, target) { }

        assertContentEquals(apk, target.readBytes())
        assertEquals("/signed/lumen-0.2.0.apk?sig=abc", storage.takeRequest().path)
    }

    @Test
    fun `the checksum is read through the same redirect by the string transport`() = runBlocking {
        redirectToStorage()
        storage.enqueue(MockResponse().setBody("0123abcd  lumen-0.2.0.apk\n"))

        val response = OkHttpTransport(client).execute(HttpRequest("GET", "$assetUrl.sha256"))

        assertEquals("0123abcd  lumen-0.2.0.apk\n", response.body)
    }

    @Test
    fun `an error status fails with its code and body`() = runBlocking {
        api.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))

        val error = assertFailsWith<HttpException> { downloader.download(assetUrl, target) { } }

        assertEquals(404, error.code)
        assertEquals("""{"message":"Not Found"}""", error.body)
        assertTrue(!target.exists())
    }

    @Test
    fun `cancelling stops a download in progress`() = runBlocking {
        // 64 KiB per second: far from finished when the first bytes arrive.
        api.enqueue(MockResponse().setBody(Buffer().write(apk)).throttleBody(64 * 1024, 1, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        val download = async { runCatching { downloader.download(assetUrl, target) { started.complete(Unit) } } }
        started.await()

        download.cancelAndJoin()

        assertFailsWith<CancellationException> { download.await() }
        assertTrue(target.length() < apk.size, "stopped at ${target.length()} of ${apk.size} bytes")
    }
}
