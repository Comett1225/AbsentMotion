package android.net

import java.io.File
import java.net.URI
import java.net.URLDecoder

class Uri private constructor(private val text: String) : Comparable<Uri> {
    private val parsed: URI? = runCatching { URI(text) }.getOrNull() ?: runCatching { URI(lenient(text)) }.getOrNull()
    val scheme: String? get() = if (windowsPath(text)) null else parsed?.scheme ?: if (text.startsWith("/")) null else text.substringBefore(':', "").ifEmpty { null }
    val path: String? get() = if (windowsPath(text)) text else parsed?.path ?: if (text.startsWith("/")) text else text.substringAfter(':', "").substringBefore('?').ifEmpty { null }
    val authority: String? get() = parsed?.authority
    val host: String? get() = parsed?.host
    val query: String? get() = parsed?.query
    val fragment: String? get() = parsed?.fragment
    val lastPathSegment: String? get() = path?.let { p -> if (windowsPath(text)) p.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') else p.trimEnd('/').substringAfterLast('/') }?.ifEmpty { null }
    val pathSegments: List<String> get() = path?.split('/', *(if (windowsPath(text)) charArrayOf('\\') else charArrayOf()))?.filter { it.isNotEmpty() } ?: emptyList()
    val isAbsolute: Boolean get() = scheme != null
    fun getQueryParameter(key: String): String? = parsed?.rawQuery?.split('&')?.firstNotNullOfOrNull { part ->
        val (k, v) = part.split('=', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        if (URLDecoder.decode(k, "UTF-8") == key) URLDecoder.decode(v, "UTF-8") else null
    }
    fun toFile(): File? = when {
        text.startsWith("/") -> File(text)
        windowsPath(text) -> File(text)
        scheme.equals("file", ignoreCase = true) -> {
            val fromParsed = parsed?.let { uri ->
                when {
                    uri.authority.equals("localhost", ignoreCase = true) && uri.path != null -> File(cleanFilePath(uri.path))
                    uri.authority != null -> networkPath(uri, File.separatorChar == '\\')?.let(::File)
                    uri.fragment != null -> decodeRawFilePath(text)?.let(::File)
                    else -> runCatching { File(uri) }.getOrNull() ?: path?.let(::cleanFilePath)?.let(::File)
                }
            }
            fromParsed ?: decodeRawFilePath(text)?.let(::File)
        }
        else -> null
    }
    fun buildUpon() = Builder(text)
    override fun toString() = text
    override fun equals(other: Any?) = other is Uri && other.text == text
    override fun hashCode() = text.hashCode()
    override fun compareTo(other: Uri) = text.compareTo(other.text)

    class Builder(private var base: String = "") {
        private val params = mutableListOf<Pair<String, String>>()
        fun scheme(s: String) = apply { base = "$s:" + base.substringAfter(':', base) }
        fun appendQueryParameter(k: String, v: String) = apply { params += k to v }
        fun build(): Uri = parse(if (params.isEmpty()) base else base + (if ('?' in base) "&" else "?") + params.joinToString("&") { "${encode(it.first)}=${encode(it.second)}" })
    }

    companion object {
        val EMPTY = Uri("")
        fun parse(text: String): Uri = Uri(text)
        private fun lenient(text: String): String = buildString {
            val isFile = text.startsWith("file:", ignoreCase = true)
            text.forEachIndexed { i, c ->
                val escaped = c == '%' && !(i + 2 < text.length && text[i + 1].isHexDigit() && text[i + 2].isHexDigit())
                if (escaped || c.isWhitespace() || c in "\"<>\\^`{|}" || c == '[' || c == ']' || (isFile && c == '#')) {
                    c.toString().toByteArray().forEach { append("%%%02X".format(it.toInt() and 0xff)) }
                } else append(c)
            }
        }
        internal fun windowsPath(raw: String): Boolean =
            raw.length >= 3 && raw[0].isLetter() && raw[1] == ':' && (raw[2] == '\\' || raw[2] == '/')
        private fun cleanFilePath(raw: String): String =
            if (raw.length >= 4 && raw[0] == '/' && raw[1].isLetter() && raw[2] == ':' && raw[3] == '/') raw.substring(1) else raw
        internal fun decodeRawFilePath(raw: String): String? {
            if (!raw.startsWith("file:", ignoreCase = true)) return null
            var rest = raw.substring(5)
            val decoded = runCatching { URLDecoder.decode(rest.replace("+", "%2B"), "UTF-8") }.getOrDefault(rest)
            if (decoded.startsWith("///")) {
                val tail = decoded.substring(2)
                return cleanFilePath(tail)
            }
            if (decoded.startsWith("//") && decoded.length > 2) return decoded
            return cleanFilePath(decoded).ifEmpty { null }
        }
        private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
        fun fromFile(file: File): Uri {
            val uri = file.absoluteFile.toURI().toString()
            return Uri(if (uri.startsWith("file://")) uri else uri.replaceFirst("file:/", "file:///"))
        }
        internal fun networkPath(uri: URI, windows: Boolean): String? {
            val host = uri.host ?: return null
            val path = uri.path ?: return null
            if (!windows || uri.userInfo != null || uri.port != -1 || path.length < 2 ||
                uri.query != null || uri.fragment != null) return null
            return "//$host$path"
        }
        fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        fun decode(s: String): String {
            if ('%' !in s) return s
            val bytes = java.io.ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length && s[i + 1].isHexDigit() && s[i + 2].isHexDigit()) {
                    bytes.write(s.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    val end = s.indexOf('%', i + 1).let { if (it < 0) s.length else it }
                    bytes.write(s.substring(i, end).toByteArray(Charsets.UTF_8))
                    i = end
                }
            }
            return bytes.toString(Charsets.UTF_8)
        }
        fun withAppendedPath(base: Uri, segment: String) = Uri(base.toString().trimEnd('/') + "/" + encode(segment))
        fun fromParts(scheme: String, ssp: String, fragment: String?) = Uri("$scheme:$ssp" + (fragment?.let { "#$it" } ?: ""))
    }
}
