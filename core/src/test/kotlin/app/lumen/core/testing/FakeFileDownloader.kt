package app.lumen.core.testing

import app.lumen.core.update.FileDownloader
import java.io.File

/** Writes [content] to the target in two chunks, or runs [behaviour] instead. Records every call. */
class FakeFileDownloader(var content: ByteArray = ByteArray(0)) : FileDownloader {
    val urls = mutableListOf<String>()
    var behaviour: (suspend (target: File) -> Unit)? = null

    override suspend fun download(url: String, target: File, onProgress: (bytesReceived: Long) -> Unit) {
        urls += url
        behaviour?.let { return it(target) }
        val half = content.size / 2
        target.writeBytes(content.copyOfRange(0, half))
        onProgress(half.toLong())
        target.appendBytes(content.copyOfRange(half, content.size))
        onProgress(content.size.toLong())
    }
}
