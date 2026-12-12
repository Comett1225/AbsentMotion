package androidx.compose.ui.text.font

import androidx.compose.ui.text.platform.Font as FileFont

private val families = java.util.concurrent.ConcurrentHashMap<String, FontFamily>()

fun FontFamily(typeface: android.graphics.Typeface): FontFamily {
    val file = typeface.file ?: return when (typeface.family) { "serif" -> FontFamily.Serif; "monospace" -> FontFamily.Monospace; else -> FontFamily.SansSerif }
    val key = "${file.path}:${file.lastModified()}:${typeface.weight}:${typeface.italic}"
    if (families.size > 64 && key !in families) families.clear()
    return families.getOrPut(key) {
        runCatching { FontFamily(FileFont(key, file.readBytes(), FontWeight(typeface.weight.coerceIn(1, 1000)), if (typeface.italic) FontStyle.Italic else FontStyle.Normal)) }.getOrDefault(FontFamily.SansSerif)
    }
}

fun Font(file: java.io.File, weight: FontWeight = FontWeight.Normal): Font = FileFont(file.path, file.readBytes(), weight)
