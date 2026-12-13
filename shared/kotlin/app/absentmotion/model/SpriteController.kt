package app.absentmotion.model

import java.util.Locale
import kotlin.math.roundToInt

const val SPRITE_EFFECT = "absent.spritecontroller"
const val COLLIDER_EFFECT = "absent.collider2d"

val SpriteStateRef = PropRef.shape("spriteState")

enum class SpriteTrigger(val xml: String) {
    Idle("idle"),
    Left("left"),
    Right("right"),
    Up("up"),
    Down("down"),
    IdleLeft("idle_left"),
    IdleRight("idle_right"),
    IdleUp("idle_up"),
    IdleDown("idle_down"),
    None(""),
}

data class SpriteCrop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun toAttr(): String = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", left, top, right, bottom)

    companion object {
        fun parse(text: String?): SpriteCrop? {
            if (text.isNullOrBlank()) return null
            val parts = text.split(',').mapNotNull { it.trim().finiteFloat() }
            if (parts.size != 4) return null
            val l = parts[0].coerceIn(0f, 0.999f)
            val t = parts[1].coerceIn(0f, 0.999f)
            val r = parts[2].coerceIn(l + 0.001f, 1f)
            val b = parts[3].coerceIn(t + 0.001f, 1f)
            return SpriteCrop(l, t, r, b)
        }
    }
}

data class SpriteFrame(val uri: String, val crop: SpriteCrop? = null)

data class SpriteState(
    val id: String,
    val name: String,
    val trigger: SpriteTrigger = SpriteTrigger.None,
    val fps: Float = 8f,
    val loop: Boolean = true,
    val flipX: Boolean = false,
    val frames: List<SpriteFrame> = emptyList(),
)

data class SpriteSpeeds(val walk: Float, val run: Float?, val sprint: Float?, val hitSize: Float)

val Layer.canSpriteControl: Boolean
    get() = kind == "shape" && mediaFill != null && !mediaFill!!.video

val Layer.spriteEffectIndex: Int
    get() = effects.indexOfFirst { it["id"] == SPRITE_EFFECT }

val Layer.spriteStates: List<SpriteState>
    get() = effects.getOrNull(spriteEffectIndex)?.children.orEmpty().filter { it.name == "spriteState" }.mapIndexed { i, s ->
        val id = s["id"]?.takeIf { it.isNotEmpty() } ?: "state_${i + 1}"
        SpriteState(
            id = id,
            name = s["name"]?.takeIf { it.isNotEmpty() } ?: id,
            trigger = SpriteTrigger.entries.firstOrNull { it.xml == (s["trigger"] ?: "") } ?: SpriteTrigger.None,
            fps = s["fps"]?.finiteFloat()?.coerceIn(0.25f, 120f) ?: 8f,
            loop = s["loop"] != "false",
            flipX = s["flipX"] == "true",
            frames = s.children.filter { it.name == "spriteFrame" }.mapNotNull { fr ->
                SpriteFrame(fr["uri"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null, SpriteCrop.parse(fr["crop"]))
            },
        )
    }

val Layer.spriteSpeeds: SpriteSpeeds?
    get() {
        val effect = effects.getOrNull(spriteEffectIndex) ?: return null
        fun number(name: String, fallback: Float) = effect.effectProperty(name)?.valueAt(t)?.finiteFloat() ?: fallback
        fun on(name: String) = effect.effectProperty(name)?.valueAt(t) == "true"
        return SpriteSpeeds(
            walk = number("walkSpeed", 300f).coerceAtLeast(1f),
            run = if (on("run")) number("runSpeed", 500f).coerceAtLeast(1f) else null,
            sprint = if (on("sprint")) number("sprintSpeed", 750f).coerceAtLeast(1f) else null,
            hitSize = number("hitSize", 0.8f).coerceAtLeast(0.01f),
        )
    }

private fun SpriteState.toXmlNode(): XmlNode = XmlNode(
    "spriteState",
    linkedMapOf(
        "id" to id,
        "name" to name,
        "trigger" to trigger.xml,
        "fps" to String.format(Locale.US, "%.2f", fps.coerceIn(0.25f, 120f)),
        "loop" to loop.toString(),
        "flipX" to flipX.toString(),
    ),
    frames.map { fr -> XmlNode("spriteFrame", linkedMapOf("uri" to fr.uri).also { a -> fr.crop?.let { a["crop"] = it.toAttr() } }) },
)

fun Layer.withSpriteStates(states: List<SpriteState>): Layer {
    val index = spriteEffectIndex
    if (index < 0) return this
    return withEffect(index) { e -> e.copy(children = e.children.filterNot { it.name == "spriteState" } + states.map { it.toXmlNode() }) }
}

fun Layer.spriteOverrideAt(timeMs: Double): Int {
    val prop = element(SpriteStateRef) ?: return 0
    val keys = prop.keyframes
    if (keys.isEmpty()) return prop["value"]?.finiteFloat()?.roundToInt() ?: 0
    val u = ((timeMs - startTime) / (endTime - startTime).coerceAtLeast(1)).toFloat()
    return (keys.lastOrNull { it.t <= u + 1e-5f } ?: keys.first()).v.finiteFloat()?.roundToInt() ?: 0
}

fun Layer.withSpriteOverride(index: Int): Layer = withProp("spriteState", "float", "$index")

fun Layer.withoutSpriteState(position: Int): Layer {
    val states = spriteStates
    if (position !in states.indices) return this
    val cut = withSpriteStates(states.filterIndexed { i, _ -> i != position })
    val prop = cut.element(SpriteStateRef) ?: return cut
    fun moved(v: String): String {
        val n = v.finiteFloat()?.roundToInt() ?: return v
        return when { n == position + 1 -> "0"; n > position + 1 -> "${n - 1}"; else -> v }
    }
    val keys = prop.keyframes
    val next = if (keys.isEmpty()) prop["value"]?.let { prop.with("value", moved(it)) } ?: prop else prop.withKeyframes(keys.map { it.copy(v = moved(it.v)) })
    return cut.withElement(SpriteStateRef, next)
}

fun defaultSpriteStates(initialUri: String?, idle: String, down: String, up: String, left: String, right: String): List<SpriteState> = listOf(
    SpriteState("idle", idle, SpriteTrigger.Idle, 6f, frames = initialUri?.takeIf { it.isNotEmpty() }?.let { listOf(SpriteFrame(it)) }.orEmpty()),
    SpriteState("walk_down", down, SpriteTrigger.Down, 7f),
    SpriteState("walk_up", up, SpriteTrigger.Up, 7f),
    SpriteState("walk_left", left, SpriteTrigger.Left, 7f),
    SpriteState("walk_right", right, SpriteTrigger.Right, 7f),
)

fun sheetFrames(uri: String, cols: Int, rows: Int, cells: List<Pair<Int, Int>>): List<SpriteFrame> {
    val cMax = cols.coerceAtLeast(1)
    val rMax = rows.coerceAtLeast(1)
    return cells.mapNotNull { (col, row) ->
        if (col !in 0 until cMax || row !in 0 until rMax) null
        else SpriteFrame(uri, SpriteCrop(col.toFloat() / cMax, row.toFloat() / rMax, (col + 1).toFloat() / cMax, (row + 1).toFloat() / rMax))
    }
}
