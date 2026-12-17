package app.lumen.core.http

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

data class HttpResponse(val code: Int, val body: String) {
    val isSuccessful: Boolean
        get() = code in 200..299
}

/** [headers] are the response headers, names in lower case (`retry-after`). */
class HttpException(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) : Exception("HTTP $code: ${body.take(300)}")

/**
 * Port for network I/O. Android provides an OkHttp implementation; tests use fakes.
 * Implementations must be cancellable (coroutine cancellation aborts the call).
 */
interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse

    /** Streams the response body line by line. Throws [HttpException] on non-2xx. */
    suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit)
}

fun HttpResponse.requireSuccess(): HttpResponse =
    if (isSuccessful) this else throw HttpException(code, body)
