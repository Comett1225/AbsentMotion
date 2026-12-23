package app.absentmotion.fonts

import app.absentmotion.model.*

fun FontLibrary.prepareText(xml: String, timeMs: Int = 0): String =
    if ("<text" in xml) prepareText(Scene.parse(xml), timeMs).toXml() else xml

internal fun FontLibrary.prepareText(scene: Scene, timeMs: Int): XmlNode =
    if (hasText(scene.node)) prepareText(scene.node, scene.fps, timeMs) else scene.node

private fun hasText(scene: XmlNode): Boolean = scene.children.any { it.name == "text" || it.child("scene")?.let(::hasText) == true }

private fun FontLibrary.prepareText(scene: XmlNode, fps: Int, timeMs: Int): XmlNode {
    val (style, custom) = emojiSelection()
    val (emoji, flags) = emojiPaths(style, custom)
    val locale = java.util.Locale.getDefault().toLanguageTag()
    val files = HashMap<String, Pair<String, Int>>()
    return scene.mapTimedLayers(fps, timeMs.toDouble()) { raw, localFps, localTime ->
        val node = raw.node
        if (node.name != "text") return@mapTimedLayers node
        val layer = raw.at(localTime.toInt(), localFps)
        val name = FontName.parse(layer.font)
        val (path, index) = files.getOrPut(layer.font) { (renderFile(layer.font) ?: android.content.AssetManager.root().resolve("fonts/Roboto/Roboto-Variable.ttf")).absolutePath to fontIndex(layer.font) }
        node.with("_fontPath", path)
            .with("_fontFamily", name.family).with("_fontIndex", "$index")
            .with("_letterSpacing", "${layer.textSpacing("letterspacing", 0f)}").with("_lineSpacing", "${layer.textSpacing("linespacing", 1f)}")
            .with("_fontWeight", "${layer.textWeight?.let { Math.round(it) } ?: name.weight}").with("_fontAxes", if (layer.textWeight != null) "true" else null).with("_fontVariation", layer.fontVariation).with("_fontItalic", "${name.italic}").with("_emoji", emoji).with("_emojiFlags", flags).with("_locale", locale)
    }
}

fun emojiPaths(bundled: Boolean, system: java.io.File? = app.absentmotion.desk.DeskOs.systemEmoji): Pair<String?, String?> =
    emojiPaths(if (bundled) EmojiStyle.Android else EmojiStyle.System, null, system)

fun emojiPaths(style: EmojiStyle, custom: java.io.File?, system: java.io.File? = app.absentmotion.desk.DeskOs.systemEmoji): Pair<String?, String?> {
    val root = android.content.AssetManager.root()
    val noto = root.resolve("emoji/NotoColorEmoji.ttf").takeIf { it.isFile }
    val flags = root.resolve("emoji/NotoColorEmojiFlags.ttf").takeIf { it.isFile }
    return when (style) {
        EmojiStyle.Android -> noto?.absolutePath to flags?.absolutePath
        EmojiStyle.Custom -> if (custom != null && custom.isFile && isValidEmojiHeader(custom)) custom.absolutePath to null
            else emojiPaths(EmojiStyle.System, null, system)
        EmojiStyle.System -> if (system != null) system.absolutePath to flags?.absolutePath.takeUnless { app.absentmotion.desk.DeskOs.mac }
            else noto?.absolutePath to flags?.absolutePath
    }
}
