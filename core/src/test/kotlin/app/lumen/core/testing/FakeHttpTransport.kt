package app.lumen.core.testing

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport

/** Routes requests by "METHOD url-suffix" to canned responses. Records every call. */
class FakeHttpTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    private val routes = mutableListOf<Pair<(HttpRequest) -> Boolean, HttpResponse>>()
    private val streams = mutableListOf<Pair<(HttpRequest) -> Boolean, List<String>>>()

    fun on(method: String, urlSuffix: String, code: Int = 200, body: String = "{}") = apply {
        routes += ({ r: HttpRequest -> r.method == method && r.url.endsWith(urlSuffix) } to
            HttpResponse(code, body))
    }

    fun onStream(urlSuffix: String, lines: List<String>) = apply {
        streams += ({ r: HttpRequest -> r.url.endsWith(urlSuffix) } to lines)
    }

    override suspend fun execute(request: HttpRequest): HttpResponse {
        requests += request
        return routes.firstOrNull { it.first(request) }?.second
            ?: HttpResponse(404, "no fake route for ${request.method} ${request.url}")
    }

    override suspend fun stream(request: HttpRequest, onLine: suspend (String) -> Unit) {
        requests += request
        val lines = streams.firstOrNull { it.first(request) }?.second
            ?: throw HttpException(404, "no fake stream for ${request.url}")
        if (streams.size > 1) streams.removeAt(streams.indexOfFirst { it.first(request) })
        lines.forEach { onLine(it) }
    }
}
