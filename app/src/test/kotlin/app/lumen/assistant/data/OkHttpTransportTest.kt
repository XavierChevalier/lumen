package app.lumen.assistant.data

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The adapter against a real HTTP server on localhost: what OkHttp actually sends and reads. */
class OkHttpTransportTest {
    private val server = MockWebServer()
    private val transport = OkHttpTransport(OkHttpClient())

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun url(path: String) = server.url(path).toString()

    @Test
    fun `execute sends method, headers and body and returns status and body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true}"""))

        val response = transport.execute(
            HttpRequest("POST", url("/repos"), mapOf("Authorization" to "Bearer t0ken"), """{"name":"lumen"}"""),
        )

        assertEquals(201, response.code)
        assertEquals("""{"ok":true}""", response.body)
        val sent = server.takeRequest()
        assertEquals("POST /repos HTTP/1.1", sent.requestLine)
        assertEquals("Bearer t0ken", sent.getHeader("Authorization"))
        assertEquals("""{"name":"lumen"}""", sent.body.readUtf8())
    }

    @Test
    fun `execute returns an error status instead of throwing`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))

        val response = transport.execute(HttpRequest("GET", url("/missing")))

        assertEquals(404, response.code)
        assertEquals("Not Found", response.body)
    }

    @Test
    fun `a POST without a body is sent with an empty one`() = runBlocking {
        server.enqueue(MockResponse())

        transport.execute(HttpRequest("POST", url("/services/light/turn_off")))

        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals(0L, sent.bodySize)
    }

    @Test
    fun `stream delivers the response line by line`() = runBlocking {
        server.enqueue(MockResponse().setBody("event: ping\ndata: {}\n\ndata: [DONE]\n"))
        val lines = mutableListOf<String>()

        transport.stream(HttpRequest("POST", url("/v1/messages"), body = "{}")) { lines += it }

        assertEquals(listOf("event: ping", "data: {}", "", "data: [DONE]"), lines)
    }

    @Test
    fun `stream reports the headers of an error response, names in lower case`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7").setBody("{}"))

        val error = assertFailsWith<HttpException> {
            transport.stream(HttpRequest("POST", url("/v1/messages"), body = "{}")) { }
        }

        assertEquals("7", error.headers["retry-after"])
    }

    @Test
    fun `stream fails with the status and body of an error response`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(529).setBody("""{"error":"overloaded"}"""))

        val error = assertFailsWith<HttpException> {
            transport.stream(HttpRequest("POST", url("/v1/messages"), body = "{}")) { }
        }

        assertEquals(529, error.code)
        assertEquals("""{"error":"overloaded"}""", error.body)
    }

    @Test
    fun `cancelling a stream stops it while the server is still sending`() = runBlocking {
        // Six bytes per second: the whole body would take close to a minute.
        server.enqueue(MockResponse().setBody("first\n" + "x".repeat(300)).throttleBody(6, 1, TimeUnit.SECONDS))
        val firstLine = CompletableDeferred<String>()

        val reading = launch {
            transport.stream(HttpRequest("GET", url("/slow"))) { firstLine.complete(it) }
        }

        withTimeout(5_000) {
            assertEquals("first", firstLine.await())
            reading.cancelAndJoin()
        }
    }

    @Test
    fun `a connection the server drops mid-answer is still reported as a network error`() = runBlocking<Unit> {
        server.enqueue(
            MockResponse().setBody("first\n" + "x".repeat(300)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )

        assertFailsWith<IOException> {
            transport.stream(HttpRequest("GET", url("/dropped"))) { }
        }
    }
}
