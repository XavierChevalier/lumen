package app.lumen.assistant.data

import app.lumen.core.http.HttpException
import app.lumen.core.update.FileDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/** Streams a public file to disk, following redirects (a GitHub release asset is served by another host). */
class OkHttpFileDownloader(private val client: OkHttpClient) : FileDownloader {
    override suspend fun download(url: String, target: File, onProgress: (bytesReceived: Long) -> Unit) =
        withContext(Dispatchers.IO) {
            val call = client.newCall(Request.Builder().url(url).get().build())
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
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            throw HttpException(response.code, response.body?.string().orEmpty())
                        }
                        val body = response.body ?: throw IOException("Empty response")
                        target.parentFile?.mkdirs()
                        body.byteStream().use { input ->
                            target.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var received = 0L
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    received += read
                                    onProgress(received)
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    // A cancelled call fails with an IOException: report the cancellation, not a network error.
                    ensureActive()
                    throw e
                } finally {
                    canceller.cancel()
                }
            }
        }
}
