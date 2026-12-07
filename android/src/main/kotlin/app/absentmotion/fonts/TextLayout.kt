package app.absentmotion.fonts

import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.os.LocaleList
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.absentmotion.model.*

private class PreparedScene(val source: XmlNode, val texts: List<XmlNode>, val out: XmlNode, val epoch: Long)

private class TextInput(val node: XmlNode, val letterSpacing: Float, val lineSpacing: Float, val weight: Int?, val variation: String?, val face: Typeface,
                        val file: String?, val index: Int, val emoji: String?, val flags: String?, val locales: LocaleList, val epoch: Long) {
    override fun equals(other: Any?): Boolean = other is TextInput && node === other.node && letterSpacing == other.letterSpacing &&
        lineSpacing == other.lineSpacing && weight == other.weight && variation == other.variation && face === other.face && file == other.file &&
        index == other.index && emoji == other.emoji && flags == other.flags && locales == other.locales && epoch == other.epoch
    override fun hashCode(): Int {
        var result = System.identityHashCode(node)
        result = 31 * result + letterSpacing.hashCode()
        result = 31 * result + lineSpacing.hashCode()
        result = 31 * result + (weight ?: 0)
        result = 31 * result + (variation?.hashCode() ?: 0)
        result = 31 * result + System.identityHashCode(face)
        result = 31 * result + (file?.hashCode() ?: 0)
        result = 31 * result + index
        result = 31 * result + (emoji?.hashCode() ?: 0)
        result = 31 * result + (flags?.hashCode() ?: 0)
        result = 31 * result + locales.hashCode()
        result = 31 * result + epoch.hashCode()
        return result
    }
}

private val preparedScenes = ArrayList<PreparedScene>()

@Volatile private var preparedRevision = Long.MIN_VALUE

private val preparedTexts = object : LinkedHashMap<TextInput, XmlNode>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextInput, XmlNode>) = size > 128
}

fun FontLibrary.prepareText(xml: String, timeMs: Int = 0): String =
    if ("<text" in xml) prepareText(Scene.parse(xml), timeMs).toXml() else xml

internal fun FontLibrary.prepareText(scene: Scene, timeMs: Int): XmlNode {
    if (!hasText(scene.node)) return scene.node
    val epoch = revision.value
    if (preparedRevision != epoch) {
        preparedRevision = epoch
        synchronized(preparedScenes) { preparedScenes.clear() }
        synchronized(preparedTexts) { preparedTexts.clear() }
    }
    val last = synchronized(preparedScenes) {
        preparedScenes.firstOrNull { it.source === scene.node && it.epoch == epoch }?.also {
            preparedScenes.remove(it)
            preparedScenes.add(0, it)
        }
    }
    val texts = ArrayList<XmlNode>()
    val node = prepareText(scene.node, scene.fps, timeMs, texts)
    if (last != null && last.texts.size == texts.size && texts.indices.all { last.texts[it] === texts[it] }) return last.out
    return node.also {
        synchronized(preparedScenes) {
            preparedScenes.removeAll { it.source === scene.node }
            preparedScenes.add(0, PreparedScene(scene.node, texts, it, epoch))
            if (preparedScenes.size > 3) preparedScenes.removeAt(preparedScenes.size - 1)
        }
    }
}

private const val UNWRAPPED = 1 shl 24

private fun hasText(scene: XmlNode): Boolean = scene.children.any { it.name == "text" || it.child("scene")?.let(::hasText) == true }

private fun FontLibrary.prepareText(scene: XmlNode, fps: Int, timeMs: Int, texts: MutableList<XmlNode>): XmlNode {
    val emoji = emojiFile()?.absolutePath
    val flags = emojiFile(flags = true)?.absolutePath
    val locales = LocaleList.getDefault()
    val files = HashMap<String, Pair<java.io.File?, Int>>()
    val epoch = revision.value
    return scene.mapTimedLayers(fps, timeMs.toDouble()) { raw, localFps, localTime ->
        val node = raw.node
        if (node.name != "text") return@mapTimedLayers node
        val layer = raw.at(localTime.toInt(), localFps)
        val weight = layer.textWeight?.let { Math.round(it) }
        val variation = layer.fontVariation
        val face = typeface(layer.font)
        val (found, index) = files.getOrPut(layer.font) { renderFile(layer.font) to fontIndex(layer.font) }
        val file = found?.takeUnless { weight == null && variation == null && it.path.startsWith("/system/") && systemFamily(layer.font) != null }?.absolutePath
        val (letters, lines) = layer.textSpacings()
        val input = TextInput(node, letters, lines, weight, variation, face, file,
            index, emoji, flags, locales, epoch)
        (synchronized(preparedTexts) { preparedTexts[input] } ?: layoutText(input, layer).also { synchronized(preparedTexts) { preparedTexts[input] = it } })
            .also(texts::add)
    }
}

private fun FontLibrary.layoutText(input: TextInput, layer: Layer): XmlNode {
    val node = input.node
    val name = FontName.parse(layer.font)
    val weight = input.weight
    val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = layer.textSize.coerceAtLeast(0.01f) * 3f
        typeface = input.face
        letterSpacing = input.letterSpacing
        listOfNotNull(weight?.let { "'wght' $it" }).plus(input.variation?.split(',')?.map { "'${it.substringBefore('=')}' ${it.substringAfter('=')}" }.orEmpty())
            .takeIf { it.isNotEmpty() }?.let { setFontVariationSettings(it.joinToString(", ")) }
    }
    val alignment = when (layer.textAlign) {
        "center" -> Layout.Alignment.ALIGN_CENTER
        "right" -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }
    val lay = { text: String ->
        StaticLayout.Builder.obtain(text, 0, text.length, paint, if (layer.onTextPath) UNWRAPPED else layer.wrapWidth.coerceAtLeast(1))
            .setAlignment(alignment).setIncludePad(true).setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setLineSpacing(0f, input.lineSpacing).build()
    }
    val layout = lay(layer.content)
    val lines = List(layout.lineCount) { index ->
        val raw = layer.content.substring(layout.getLineStart(index), layout.getLineEnd(index))
        val line = if (raw.lastOrNull()?.isWhitespace() == true) raw.dropLast(1) else raw
        val spaces = line.count { it == ' ' }
        val spacing = if (layer.textAlign == "justify" && index < layout.lineCount - 1 && !raw.endsWith('\n') && spaces > 0)
            (layer.wrapWidth - layout.getLineWidth(index)) / spaces else 0f
        XmlNode("_line", mapOf("rtl" to "${layout.getParagraphDirection(index) < 0}",
            "wordSpacing" to "$spacing", "from" to "${layout.getLineStart(index)}"), text = line)
    }
    return node.with("_fontPath", input.file).with("_fontFamily", systemFamily(layer.font) ?: name.family)
        .with("_fontIndex", "${input.index}")
        .with("_letterSpacing", "${paint.letterSpacing}").with("_lineSpacing", "${input.lineSpacing}")
        .with("_fontWeight", "${weight ?: name.weight}").with("_fontAxes", if (weight != null) "true" else null).with("_fontVariation", input.variation).with("_fontItalic", "${name.italic}").with("_emoji", input.emoji).with("_emojiFlags", input.flags)
        .with("_locale", input.locales.takeUnless { it.isEmpty }?.get(0)?.toLanguageTag())
        .let { if (typefaceFellBack(layer.font)) it else it.withChild("_layout", XmlNode("_layout", children = lines)) }
}
