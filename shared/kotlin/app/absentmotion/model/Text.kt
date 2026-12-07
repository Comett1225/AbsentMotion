package app.absentmotion.model

import kotlin.math.cos
import kotlin.math.sin

val Layer.content: String get() = node.child("content")?.text ?: ""
val Layer.font: String get() = node["font"] ?: ""
val Layer.textSize: Float get() = node["size"]?.finiteFloat() ?: 18f
val Layer.wrapWidth: Int get() = node["wrapWidth"]?.toIntOrNull() ?: 512
val Layer.textAlign: String get() = node["align"] ?: "left"
val Layer.onTextPath: Boolean get() = kind == "text" && effects.any { it["id"] == "absent.textpath" && it["hidden"] != "true" }
private val ControlLineBreaks = Regex("[\u000B\u000C\u0085]")
fun String.withPlainLineBreaks() = replace(ControlLineBreaks, "\n")
fun Layer.withContent(value: String) = copy(node = node.withChild("content", XmlNode("content", text = value.withPlainLineBreaks())))
fun Layer.withFont(value: String) = copy(node = node.with("font", value))
fun Layer.withTextSize(value: Float) = copy(node = node.with("size", formatFloats(floatArrayOf(value))))
fun Layer.withWrapWidth(value: Int) = copy(node = node.with("wrapWidth", "${value.coerceAtLeast(1)}"))
fun Layer.withTextAlign(value: String) = copy(node = node.with("align", value))
fun Layer.textSpacings(): Pair<Float, Float> {
    var letters = 0f
    var lines = 1f
    val effect = node.children.firstOrNull { it.name == "effect" && it["id"] in app.absentmotion.engine.TextSpacingEffects && it["hidden"] != "true" } ?: return letters to lines
    for (property in effect.children) {
        if (property.name != "property") continue
        when (property["name"]) {
            "letterspacing" -> property.valueAt(t)?.finiteFloat()?.let { letters = it }
            "linespacing" -> property.valueAt(t)?.finiteFloat()?.let { lines = it }
        }
    }
    return letters to lines
}

fun Layer.textSpacing(name: String, fallback: Float): Float {
    val (letters, lines) = textSpacings()
    return when (name) {
        "letterspacing" -> letters
        "linespacing" -> lines
        else -> node.children.firstOrNull { it.name == "effect" && it["id"] in app.absentmotion.engine.TextSpacingEffects && it["hidden"] != "true" }
            ?.children?.firstOrNull { it.name == "property" && it["name"] == name }?.valueAt(t)?.finiteFloat() ?: fallback
    }
}

val Layer.fontWeight: Float? get() = effects.lastOrNull { it["id"] == app.absentmotion.engine.FONT_WEIGHT_EFFECT && it["hidden"] != "true" }
    ?.let { e -> (e.children.firstOrNull { it.name == "property" && it["name"] == "weight" }?.valueAt(t)?.finiteFloat() ?: 400f).coerceIn(1f, 1000f) }

const val FONT_AXIS = "fontAxis."
fun fontAxisRef(tag: String) = PropRef.shape(FONT_AXIS + tag)
private fun XmlNode.isFontAxis() = name == "property" && this["name"]?.startsWith(FONT_AXIS) == true
val Layer.fontAxes: Map<String, Float> get() = node.children.filter { it.isFontAxis() }.mapNotNull { p ->
    p["name"]!!.removePrefix(FONT_AXIS).takeIf { it.length == 4 }?.let { tag -> p.valueAt(t)?.finiteFloat()?.let { tag to it } }
}.toMap()
val Layer.textWeight: Float? get() = fontWeight ?: fontAxes["wght"]?.coerceIn(1f, 1000f)
val Layer.fontVariation: String? get() = (fontAxes - "wght").entries.takeIf { it.isNotEmpty() }?.joinToString(",") { "${it.key}=${it.value}" }
fun Layer.withFontAxis(tag: String, value: Float) = withProp(FONT_AXIS + tag, "float", value)
fun Layer.withoutStillFontAxes() = copy(node = node.copy(children = node.children.filterNot { it.isFontAxis() && !it.isKeyframed }))

fun Layer.withResizedTextWrap(width: Int): Layer {
    val offset = when (textAlign) { "center" -> 0f; "right" -> -(width - wrapWidth) / 2f; else -> (width - wrapWidth) / 2f }
    if (offset == 0f) return withWrapWidth(width)
    val turn = Math.toRadians(transform("rotation", 0f)[0].toDouble())
    val along = offset * scale[0]
    val transform = node.child("transform") ?: XmlNode("transform")
    val location = transform.child("location") ?: XmlNode("location", mapOf("value" to "0,0,0"))
    fun translated(value: String?): String {
        val parts = value?.split(',')?.map { it.finiteFloat() ?: 0f } ?: emptyList()
        val values = FloatArray(maxOf(3, parts.size)) { parts.getOrElse(it) { 0f } }
        values[0] += (along * cos(turn)).toFloat()
        values[1] += (along * sin(turn)).toFloat()
        return formatFloats(values)
    }
    val moved = location.copy(attrs = if (location["value"] != null) location.attrs + ("value" to translated(location["value"])) else location.attrs,
        children = location.children.map { if (it.name == "kf") it.with("v", translated(it["v"])) else it })
    return copy(node = node.with("wrapWidth", "$width")
        .withChild("transform", transform.withChild("location", moved)))
}
