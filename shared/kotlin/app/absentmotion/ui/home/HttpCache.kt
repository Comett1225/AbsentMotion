package app.absentmotion.ui.home

import app.absentmotion.library.sha256String
import app.absentmotion.library.writeAtomically
import app.absentmotion.library.writeFileAtomically
import app.absentmotion.platform.readAtMost
import java.io.File
import java.net.HttpURLConnection
import java.util.zip.GZIPInputStream

internal class HttpCache(private val dir: File) {
    fun get(http: TrustedHttp, url: String, maxBytes: Int, headers: Map<String, String> = emptyMap()): ByteArray? {
        val vary = headers.entries
            .filterNot { it.key.equals("Accept-Encoding", ignoreCase = true) || it.key.equals("If-None-Match", ignoreCase = true) }
            .map { it.key.lowercase(java.util.Locale.ROOT) to it.value }
            .sortedWith(compareBy({ it.first }, { it.second }))
        val keyInput = if (vary.isEmpty()) url else vary.joinToString("\n", prefix = "$url\n") { "${it.first}:${it.second}" }
        val key = sha256String(keyInput).take(32)
        val body = File(dir, "$key.body")
        val tag = File(dir, "$key.etag")
        val etag = if (body.isFile && body.length() <= maxBytes && tag.isFile) runCatching { tag.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } else null
        val ask = headers + ("Accept-Encoding" to "gzip") + (etag?.let { mapOf("If-None-Match" to it) } ?: emptyMap())
        return http.get(url, ask) { connection ->
            when (connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> runCatching {
                    if (body.length() > maxBytes) null
                    else body.inputStream().use { it.readAtMost(maxBytes + 1) }.takeIf { it.size <= maxBytes }
                }.getOrNull()
                HttpURLConnection.HTTP_OK -> {
                    val raw = connection.inputStream
                    val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
                    val bytes = stream.use { it.readAtMost(maxBytes + 1) }
                    if (bytes.size > maxBytes) return@get null
                    connection.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                        runCatching {
                            dir.mkdirs()
                            if (tag.exists() && !tag.delete()) throw java.io.IOException("Failed to clear stale etag")
                            writeFileAtomically(body, sync = false) { it.write(bytes) }
                            writeAtomically(tag, value, sync = false)
                        }
                    } ?: runCatching { tag.delete() }
                    bytes
                }
                else -> null
            }
        }
    }
}
