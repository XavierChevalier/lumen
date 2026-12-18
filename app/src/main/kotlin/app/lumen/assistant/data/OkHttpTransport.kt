package app.lumen.assistant.data

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class OkHttpTransport(private val client: OkHttpClient) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        client.newCall(request.toOkHttp()).await().use { HttpResponse(it.code, it.body?.string().orEmpty()) }
    }

    override suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit) =
        withContext(Dispatchers.IO) {
            val call = client.newCall(request.toOkHttp())
            coroutineScope {
                // Blocking socket reads ignore coroutine cancellation: cancel the call from a sibling.
                val canceller = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
                try {
                    call.await().use { response ->
                        if (!response.isSuccessful) {
                            throw HttpException(response.code, response.body?.string().orEmpty(), response.headerMap())
                        }
                        val source = response.body?.source() ?: return@use
                        while (true) {
                            ensureActive()
                            val line = source.readUtf8Line() ?: break
                            onLine(line)
                        }
                    }
                } catch (e: IOException) {
                    // call.cancel() makes the blocked read throw "Socket closed": that is the
                    // cancellation itself, not a network error to show (and read aloud) to the user.
                    ensureActive()
                    throw e
                } finally {
                    canceller.cancel()
                }
            }
        }

    private fun HttpRequest.toOkHttp(): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        val mediaType = (headers["Content-Type"] ?: headers["content-type"] ?: "application/json").toMediaType()
        val requestBody = body?.toRequestBody(mediaType)
            ?: if (method in setOf("POST", "PUT", "PATCH")) "".toRequestBody(mediaType) else null
        return builder.method(method, requestBody).build()
    }

    private fun Response.headerMap(): Map<String, String> =
        headers.names().associate { it.lowercase() to header(it).orEmpty() }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            },
        )
    }
}
