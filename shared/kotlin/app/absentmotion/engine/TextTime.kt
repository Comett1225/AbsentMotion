package app.absentmotion.engine

import app.absentmotion.compat.ForeignEffectIds
import app.absentmotion.model.FONT_AXIS
import app.absentmotion.model.XmlNode

const val FONT_WEIGHT_EFFECT = "absent.fontweight"
const val TEXT_SPACING_EFFECT = "absent.textspacing"
val TextSpacingEffects = setOf(TEXT_SPACING_EFFECT, ForeignEffectIds.TEXT_SPACING)
private val timedTextIds = TextSpacingEffects + FONT_WEIGHT_EFFECT

internal fun animatesTextSpacing(xml: String): Boolean = animatesTextSpacing(XmlNode.parse(xml))

internal fun animatesTextSpacing(node: XmlNode): Boolean {
    if (node.name == "effect" && node["id"] in timedTextIds &&
        node.children.any { parameter -> parameter.children.any { it.name == "kf" } }) return true
    if (node.name == "property" && node["name"]?.startsWith(FONT_AXIS) == true && node.children.any { it.name == "kf" }) return true
    return node.children.any(::animatesTextSpacing)
}
