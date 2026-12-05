package app.absentmotion.tools.custom

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import app.absentmotion.model.XmlNode

internal object ToolLogo {
    private val Shape = setOf("fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "fill-rule", "clip-rule", "opacity", "fill-opacity", "stroke-opacity")
    private val Allowed = mapOf("svg" to Shape + setOf("viewBox", "width", "height", "version", "xmlns"), "g" to Shape, "path" to Shape + "d")
    private val Values = mapOf("stroke-linecap" to setOf("butt", "round", "square"), "stroke-linejoin" to setOf("miter", "round", "bevel"),
        "fill-rule" to setOf("nonzero", "evenodd"), "clip-rule" to setOf("nonzero", "evenodd"), "fill" to setOf("currentColor", "none"), "stroke" to setOf("currentColor", "none"))
    private val Numbers = setOf("stroke-width", "stroke-miterlimit", "opacity", "fill-opacity", "stroke-opacity", "width", "height")
    private val Number = Regex("[0-9]*\\.?[0-9]+(px)?")
    private val PathData = Regex("[MmLlHhVvCcSsQqTtAaZz0-9eE.,+\\- \t\r\n]*")
    private val cache = java.util.concurrent.ConcurrentHashMap<String, ImageVector>()

    fun parse(text: String): ImageVector? {
        if (text.length > MAX_LOGO_BYTES) return null
        cache[text]?.let { return it }
        val lower = text.lowercase()
        if (listOf("<!doctype", "<!entity", "<![cdata[").any { it in lower } || "<?" in text.removePrefix("\uFEFF").trimStart().replace(Regex("\\A<\\?xml[^?]*\\?>"), "")) return null
        val root = runCatching { XmlNode.parse(text, 200) }.getOrNull() ?: return null
        if (root.name != "svg" || root["viewBox"]?.trim()?.split(Regex("[\\s,]+")) != listOf("0", "0", "24", "24")) return null
        val builder = ImageVector.Builder("logo", 24.dp, 24.dp, 24f, 24f)
        var paths = 0
        fun walk(node: XmlNode, inherited: Map<String, String>, top: Boolean): Boolean {
            val allowed = Allowed[node.name] ?: return false
            if (node.name == "svg" && !top) return false
            if (node.text.isNotBlank()) return false
            for ((key, value) in node.attrs) {
                if (key !in allowed) return false
                Values[key]?.let { if (value !in it) return false }
                if (key in Numbers && !Number.matches(value)) return false
                if (key == "d" && (!PathData.matches(value) || value.length > 8000)) return false
            }
            val style = inherited + node.attrs.filterKeys { it in Shape }
            if (node.name == "path") {
                val nodes = runCatching { addPathNodes(node["d"] ?: return false) }.getOrNull() ?: return false
                if (nodes.isEmpty()) return false
                val fill = style["fill"] ?: "currentColor"
                val stroke = style["stroke"] ?: "none"
                val opacity = style["opacity"]?.removeSuffix("px")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
                builder.addPath(
                    nodes,
                    pathFillType = if ((style["fill-rule"] ?: style["clip-rule"]) == "evenodd") PathFillType.EvenOdd else PathFillType.NonZero,
                    fill = if (fill == "none") null else SolidColor(Color.Black),
                    fillAlpha = opacity * (style["fill-opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f),
                    stroke = if (stroke == "none") null else SolidColor(Color.Black),
                    strokeAlpha = opacity * (style["stroke-opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f),
                    strokeLineWidth = style["stroke-width"]?.removeSuffix("px")?.toFloatOrNull()?.coerceIn(0f, 24f) ?: 1f,
                    strokeLineCap = when (style["stroke-linecap"]) { "round" -> StrokeCap.Round; "square" -> StrokeCap.Square; else -> StrokeCap.Butt },
                    strokeLineJoin = when (style["stroke-linejoin"]) { "round" -> StrokeJoin.Round; "bevel" -> StrokeJoin.Bevel; else -> StrokeJoin.Miter },
                    strokeLineMiter = style["stroke-miterlimit"]?.toFloatOrNull()?.coerceIn(1f, 20f) ?: 4f,
                )
                paths++
            }
            return node.children.all { walk(it, style, false) }
        }
        if (!walk(root, emptyMap(), true) || paths == 0) return null
        return builder.build().also { if (cache.size < 64) cache[text] = it }
    }
}
