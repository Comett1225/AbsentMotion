package app.absentmotion.fonts

import app.absentmotion.R
import app.absentmotion.i18n.AppText

data class FontName(val source: String, val family: String, val weight: Int = 400, val italic: Boolean = false) {
    val xml: String = if (source == "imported") "imported?name=${escape(family)}"
        else "googlefonts?name=${escape(family)}&weight=$weight" + if (italic) "&italic=1" else ""
    val searchKey: String = GoogleFonts.key(family)
    val label: String get() = if (source == "imported") family.substringBeforeLast('.') else
        AppText.get(if (italic) R.string.library_font_label_italic else R.string.library_font_label, family, weights[weight]?.let { AppText.get(it) } ?: weight.toString())
    companion object {
        fun assetFolder(family: String) = family.replace(Regex("[^A-Za-z0-9]"), "")
        val Default = FontName("googlefonts", "Roboto")
        val weights = mapOf(
            100 to R.string.library_font_thin, 200 to R.string.library_font_extra_light, 300 to R.string.library_font_light, 400 to R.string.library_font_regular,
            500 to R.string.library_font_medium, 600 to R.string.library_font_semi_bold, 700 to R.string.library_font_bold, 800 to R.string.library_font_extra_bold,
            900 to R.string.library_font_black,
        )
        private fun escape(value: String) = buildString { value.forEach { if (it in "%&#+") append("%%%02X".format(it.code)) else append(it) } }
        private val Escaped = Regex("(?:%[0-9A-Fa-f]{2})+")
        private val Next = Regex("&(?=[A-Za-z_]+=)")
        private val Parsed = java.util.concurrent.ConcurrentHashMap<String, FontName>()
        private fun unescape(value: String) = Escaped.replace(value) { found ->
            val bytes = found.value.chunked(3).map { it.substring(1).toInt(16).toByte() }.toByteArray()
            runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrDefault(found.value)
        }
        fun parse(value: String): FontName {
            if (value.isEmpty()) return Default
            Parsed[value]?.let { return it }
            val query = HashMap<String, String>()
            value.substringAfter('?', "").split(Next).forEach { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { query.putIfAbsent(it[0], unescape(it[1])) } }
            val made = FontName(value.substringBefore('?'), query["name"] ?: "Roboto",
                query["weight"]?.toIntOrNull()?.coerceIn(100, 900) ?: 400,
                query["italic"] == "1")
            if (Parsed.size > 512) Parsed.clear()
            return Parsed.putIfAbsent(value, made) ?: made
        }
    }
}
