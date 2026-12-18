package app.lumen.core.testing

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport

/** Routes requests by "METHOD url-suffix" to canned responses. Records every call. */
class FakeHttpTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    private val routes = mutableListOf<Pair<(HttpRequest) -> Boolean, HttpResponse>>()
    private val streams = mutableListOf<Pair<(HttpRequest) -> Boolean, suspend (suspend (String) -> Unit) -> Unit>>()

    fun on(method: String, urlSuffix: String, code: Int = 200, body: String = "{}") = apply {
        routes += ({ r: HttpRequest -> r.method == method && r.url.endsWith(urlSuffix) } to
            HttpResponse(code, body))
    }

    /** Several streams on one url are served in the order they were declared; the last one stays. */
    fun onStream(urlSuffix: String, lines: List<String>) = onStream(urlSuffix) { emit -> lines.forEach { emit(it) } }

    /** A stream that fails: before anything was received, or after [lines] (connection cut midway). */
    fun onStreamFailure(urlSuffix: String, error: Exception, lines: List<String> = emptyList()) =
        onStream(urlSuffix) { emit ->
            lines.forEach { emit(it) }
            throw error
        }

    fun onStream(urlSuffix: String, script: suspend (emit: suspend (String) -> Unit) -> Unit) = apply {
        streams += ({ r: HttpRequest -> r.url.endsWith(urlSuffix) } to script)
    }

    override suspend fun execute(request: HttpRequest): HttpResponse {
        requests += request
        return routes.firstOrNull { it.first(request) }?.second
            ?: HttpResponse(404, "no fake route for ${request.method} ${request.url}")
    }

    override suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit) {
        requests += request
        val script = streams.firstOrNull { it.first(request) }?.second
            ?: throw HttpException(404, "no fake stream for ${request.url}")
        if (streams.size > 1) streams.removeAt(streams.indexOfFirst { it.first(request) })
        script(onLine)
    }
}
