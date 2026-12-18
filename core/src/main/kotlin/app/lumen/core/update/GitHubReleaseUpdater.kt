package app.lumen.core.update

import app.lumen.core.http.HttpException
import app.lumen.core.http.HttpRequest
import app.lumen.core.http.HttpResponse
import app.lumen.core.http.HttpTransport
import app.lumen.core.http.requireSuccess
import app.lumen.core.json.asArrayOrEmpty
import app.lumen.core.json.asObjectOrNull
import app.lumen.core.json.parseObject
import app.lumen.core.json.stringOrNull
import app.lumen.core.json.stringValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Updates from the GitHub releases of a public repository. A release carries `lumen-X.Y.Z.apk` and
 * `lumen-X.Y.Z.apk.sha256` (see CONTRIBUTING.md#releases). [token] is optional: when the GitHub tools
 * have one, the check uses it for its higher rate limit; downloads never carry it.
 * [downloadDir] only ever holds the APK being installed.
 */
class GitHubReleaseUpdater(
    private val transport: HttpTransport,
    private val files: FileDownloader,
    private val token: () -> String,
    private val downloadDir: File,
    private val owner: String = "XavierChevalier",
    private val repo: String = "lumen",
    private val baseUrl: String = "https://api.github.com",
) : AppUpdater {
    override suspend fun check(installedVersion: String): UpdateCheck {
        val response = try {
            transport.execute(latestReleaseRequest())
        } catch (e: IOException) {
            return UpdateCheck.Unavailable("GitHub est injoignable : vérifie la connexion.")
        }
        if (!response.isSuccessful) return UpdateCheck.Unavailable(explain(response))
        val release = try {
            parseObject(response.body)
        } catch (e: IllegalArgumentException) {
            return UpdateCheck.Unavailable("Réponse de GitHub illisible. Réessaie plus tard.")
        }

        val latest = release.stringOrNull("tag_name")?.let(AppVersion::parseOrNull)
        val installed = AppVersion.parseOrNull(installedVersion)
        if (latest == null || installed == null || latest <= installed) {
            discardDownloads()
            return UpdateCheck.UpToDate
        }
        val assets = release["assets"].asArrayOrEmpty().mapNotNull { it.asObjectOrNull()?.toAsset() }
        // A release without its APK and checksum (not attached yet, or never: v0.1.0) has nothing to install.
        val apk = assets.firstOrNull { it.name.endsWith(".apk") } ?: return UpdateCheck.UpToDate
        val checksum = assets.firstOrNull { it.name == "${apk.name}.sha256" } ?: return UpdateCheck.UpToDate
        val notes = ReleaseNotes.parse(release.stringOrNull("body").orEmpty())
        return UpdateCheck.Available(AvailableUpdate(latest, notes, apk, checksum))
    }

    override suspend fun download(update: AvailableUpdate, onProgress: (Float) -> Unit): UpdateDownload {
        return try {
            val published = transport.execute(HttpRequest("GET", update.checksum.url)).requireSuccess()
            val expected = sha256Pattern.find(published.body.trim())?.value?.lowercase()
                ?: return UpdateDownload.Failed("Somme de contrôle de la release illisible : installation refusée.")

            val apk = File(downloadDir, update.apk.name)
            discardDownloads(except = apk)
            if (apk.isFile && sha256(apk) == expected) return UpdateDownload.Ready(apk)

            val partial = File(downloadDir, "${apk.name}.part")
            try {
                files.download(update.apk.url, partial) { received ->
                    if (update.apk.size > 0) onProgress((received.toFloat() / update.apk.size).coerceIn(0f, 1f))
                }
                if (sha256(partial) != expected) {
                    return UpdateDownload.Failed(
                        "Le fichier téléchargé ne correspond pas à la somme de contrôle de la release : " +
                            "installation refusée.",
                    )
                }
                Files.move(partial.toPath(), apk.toPath(), StandardCopyOption.REPLACE_EXISTING)
                UpdateDownload.Ready(apk)
            } finally {
                partial.delete()
            }
        } catch (e: HttpException) {
            UpdateDownload.Failed("GitHub a refusé le téléchargement (${e.code}). Réessaie plus tard.")
        } catch (e: IOException) {
            UpdateDownload.Failed("Téléchargement interrompu : vérifie la connexion et réessaie.")
        }
    }

    private fun discardDownloads(except: File? = null) {
        downloadDir.mkdirs()
        downloadDir.listFiles()?.filter { it != except }?.forEach { it.delete() }
    }

    private fun latestReleaseRequest() = HttpRequest(
        method = "GET",
        url = "$baseUrl/repos/$owner/$repo/releases/latest",
        headers = buildMap {
            put("Accept", "application/vnd.github+json")
            put("X-GitHub-Api-Version", "2022-11-28")
            // Not needed on a public repository: only lifts the rate limit (60 requests an hour per address without).
            token().takeIf { it.isNotBlank() }?.let { put("Authorization", "Bearer $it") }
        },
    )

    private fun JsonObject.toAsset(): ReleaseAsset? {
        // The name becomes a file name in downloadDir: never a path.
        val name = stringOrNull("name")?.takeIf { File(it).name == it } ?: return null
        val url = stringOrNull("browser_download_url") ?: return null
        return ReleaseAsset(name, url, this["size"].stringValue()?.toLongOrNull() ?: 0)
    }

    private fun explain(response: HttpResponse): String = when {
        response.code == 429 || (response.code == 403 && "rate limit" in response.body.lowercase()) ->
            "Trop de demandes à GitHub pour l'instant : réessaie dans une heure."
        response.code == 401 -> "GitHub refuse le token (401) : corrige-le ou efface-le dans Réglages › Code."
        response.code == 404 -> "Aucune release publiée sur $owner/$repo (404)."
        else -> "GitHub a répondu ${response.code}. Réessaie plus tard."
    }

    private suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        // The .sha256 asset is the output of sha256sum: "<hex>  lumen-X.Y.Z.apk".
        val sha256Pattern = Regex("""^[0-9a-fA-F]{64}\b""")
    }
}
