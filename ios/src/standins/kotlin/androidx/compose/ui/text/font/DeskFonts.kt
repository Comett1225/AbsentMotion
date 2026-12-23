package androidx.compose.ui.text.font

import androidx.compose.ui.text.platform.Font as FileFont
import androidx.compose.ui.text.platform.Typeface as SkiaTypeface

private val families = java.util.concurrent.ConcurrentHashMap<String, FontFamily>()

fun FontFamily(typeface: android.graphics.Typeface): FontFamily {
    val file = typeface.file ?: return when (typeface.family) { "serif" -> FontFamily.Serif; "monospace" -> FontFamily.Monospace; else -> FontFamily.SansSerif }
    val key = "${file.path}:${file.lastModified()}:${typeface.index}:${typeface.weight}:${typeface.italic}"
    if (families.size > 64 && key !in families) families.clear()
    return families.getOrPut(key) {
        runCatching {
            if (typeface.index != 0) {
                val face = org.jetbrains.skia.FontMgr.default.makeFromFile(file.path, typeface.index) ?: return@runCatching FontFamily.SansSerif
                FontFamily(SkiaTypeface(face, key))
            } else {
                FontFamily(FileFont(key, file.readBytes(), FontWeight(typeface.weight.coerceIn(1, 1000)), if (typeface.italic) FontStyle.Italic else FontStyle.Normal))
            }
        }.getOrDefault(FontFamily.SansSerif)
    }
}

fun Font(file: java.io.File, weight: FontWeight = FontWeight.Normal): Font = FileFont(file.path, file.readBytes(), weight)
