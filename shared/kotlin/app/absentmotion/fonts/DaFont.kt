package app.absentmotion.fonts

import app.absentmotion.library.linkHttp
import app.absentmotion.library.standardHttps
import app.absentmotion.platform.readAtMost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection

class DaFontItem(val name: String, val author: String, val licence: String, val slug: String, val preview: String?)

class DaFontPage(val items: List<DaFontItem>, val more: Boolean)

private const val DaFontAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
private const val MaxDaFontPage = 2 shl 20
private const val MaxDaFontPreview = 512 shl 10
private val DaFontHosts = setOf("www.dafont.com", "dl.dafont.com")
private val GlyphSpans = Regex("""<span[^>]*class="contain"[^>]*>[\s\S]*?</span>""")
private val HtmlTags = Regex("<[^>]*>")
private val HtmlEntity = Regex("""&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});""")
private val NamedEntities = mapOf("amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "nbsp" to " ")
private val AuthorLink = Regex("""\sby\s+<a\b[^>]*>([\s\S]*?)</a>""")
private val LicenceLink = Regex("""<a class="tdn help black"[^>]*>([\s\S]*?)</a>""")
private val DownloadSlug = Regex("""//dl\.dafont\.com/dl/\?f=([\w.-]+)""")
private val PreviewPath = Regex("""background-image:url\((/img/preview/[^)"'\s]+)\)""")
private val TopRank = Regex("""<b>\s*\d+\.\s*</b>""")
private const val Cp1252High = "\u20ac\u0081\u201a\u0192\u201e\u2026\u2020\u2021\u02c6\u2030\u0160\u2039\u0152\u008d\u017d\u008f\u0090\u2018\u2019\u201c\u201d\u2022\u2013\u2014\u02dc\u2122\u0161\u203a\u0153\u009d\u017e\u0178"

fun daFontPageUrl(query: String?, page: Int): String {
    val text = query?.trim().orEmpty()
    val next = if (page > 1) "page=$page" else ""
    return if (text.isEmpty()) "https://www.dafont.com/top.php" + if (next.isEmpty()) "" else "?$next"
    else daFontUrl(text) + if (next.isEmpty()) "" else "&$next"
}

fun parseDaFont(html: String, page: Int): DaFontPage {
    val items = html.split("<div class=\"lv1left dfbg\">").drop(1).mapNotNull { block ->
        val slug = DownloadSlug.find(block)?.groupValues?.get(1) ?: return@mapNotNull null
        val head = TopRank.replace(block.substringBefore("</div>"), "")
        val by = AuthorLink.find(head)
        DaFontItem(
            plainText(if (by != null) head.substring(0, by.range.first) else head).ifEmpty { slug },
            by?.let { plainText(it.groupValues[1]) }.orEmpty(),
            LicenceLink.find(block)?.let { plainText(it.groupValues[1]) }.orEmpty(),
            slug,
            PreviewPath.find(block)?.let { "https://www.dafont.com" + it.groupValues[1] },
        )
    }.distinctBy { it.slug }
    return DaFontPage(items, items.isNotEmpty() && "page=${page + 1}\"" in html)
}

private fun plainText(html: String): String = HtmlEntity.replace(HtmlTags.replace(GlyphSpans.replace(html, ""), "")) { match ->
    val entity = match.groupValues[1]
    when {
        entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)
        entity.startsWith("#") -> entity.drop(1).toIntOrNull()
        else -> return@replace NamedEntities[entity.lowercase()] ?: match.value
    }?.takeIf { it in 0x20..0x10ffff && it !in 0xd800..0xdfff }?.let { Character.toChars(it).concatToString() } ?: match.value
}.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

private fun daFontGet(url: String, limit: Int): ByteArray? =
    linkHttp(timeout = 15_000) { standardHttps(it) && it.host?.lowercase() in DaFontHosts }.get(url, mapOf("User-Agent" to DaFontAgent)) { response ->
        if (response.responseCode != HttpURLConnection.HTTP_OK) null
        else response.inputStream.use { it.readAtMost(limit + 1) }.takeIf { it.size <= limit }
    }

internal fun windows1252(bytes: ByteArray): String = buildString(bytes.size) {
    for (b in bytes) { val c = b.toInt() and 0xff; append(if (c in 0x80..0x9f) Cp1252High[c - 0x80] else c.toChar()) }
}

suspend fun daFontSearch(query: String?, page: Int): DaFontPage = runInterruptible(Dispatchers.IO) {
    parseDaFont(windows1252(daFontGet(daFontPageUrl(query, page), MaxDaFontPage) ?: throw IOException()), page)
}

suspend fun daFontPreview(url: String): ByteArray? = runInterruptible(Dispatchers.IO) { runCatching { daFontGet(url, MaxDaFontPreview) }.getOrNull() }

suspend fun daFontDownload(slug: String, dir: File): File = runInterruptible(Dispatchers.IO) {
    val bytes = daFontGet("https://dl.dafont.com/dl/?f=$slug", MAX_ZIP_BYTES) ?: throw IOException()
    File(dir.apply { mkdirs() }, "$slug.zip").apply { writeBytes(bytes) }
}
