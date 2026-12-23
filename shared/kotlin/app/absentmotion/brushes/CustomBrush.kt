package app.absentmotion.brushes

import app.absentmotion.model.BrushLook
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

const val BrushFileMaxBytes = 1 shl 20
private const val ImageMaxBytes = 512 shl 10
private const val ImageMaxSide = 1024
internal const val TipSide = 256

class CustomBrush(
    val name: String,
    val creator: String = "",
    val hardness: Float = 1f,
    val minSize: Float = 0f,
    val curve: Float = 1f,
    val spacing: Float = 0.1f,
    val flow: Float = 1f,
    val fade: Float = 0f,
    val grain: Float = 0f,
    val grainSize: Float = 1f,
    val tip: ByteArray? = null,
    val texture: ByteArray? = null,
    val format: String = "",
) {
    val tipKey: String? = tip?.let(::imageKey)
    val textureKey: String? = texture?.let(::imageKey)
    val id: String by lazy {
        imageKey(listOf(name, creator, hardness, minSize, curve, spacing, flow, fade, grain, grainSize, tipKey, textureKey).joinToString("|").toByteArray())
    }

    val look: BrushLook get() = BrushLook("custom", minSize, curve, spacing, flow, fade, grain, grainSize, tipKey, textureKey)

    val images: Map<String, String> get() = buildMap {
        if (tip != null && tipKey != null) put(tipKey, Base64.getEncoder().encodeToString(tip))
        if (texture != null && textureKey != null) put(textureKey, Base64.getEncoder().encodeToString(texture))
    }

    override fun equals(other: Any?) = other is CustomBrush && other.id == id
    override fun hashCode() = id.hashCode()

    fun encode(): ByteArray {
        val json = JSONObject().put("format", "absentmotion-brush").put("version", 1).put("name", name)
        if (creator.isNotEmpty()) json.put("creator", creator)
        json.put("hardness", hardness.toDouble()).put("minSize", minSize.toDouble()).put("curve", curve.toDouble()).put("spacing", spacing.toDouble())
            .put("flow", flow.toDouble()).put("fade", fade.toDouble()).put("grain", grain.toDouble()).put("grainSize", grainSize.toDouble())
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("brush.json", json.toString(1).toByteArray())
            tip?.let { entry("tip.png", it) }
            texture?.let { entry("texture.png", it) }
        }
        return out.toByteArray()
    }

    fun copy(name: String = this.name, creator: String = this.creator, format: String = this.format) =
        CustomBrush(name, creator, hardness, minSize, curve, spacing, flow, fade, grain, grainSize, tip, texture, format)

    companion object {
        fun decode(bytes: ByteArray): CustomBrush {
            if (bytes.size > BrushFileMaxBytes) throw BrushImportError(BrushProblem.TooLarge)
            val entries = HashMap<String, ByteArray>()
            try {
                ZipInputStream(bytes.inputStream()).use { zip ->
                    var total = 0L
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val data = readLimited(zip, ImageMaxBytes + 1)
                        total += data.size
                        if (total > BrushFileMaxBytes * 2L) throw BrushImportError(BrushProblem.TooLarge)
                        if (entry.name in setOf("brush.json", "tip.png", "texture.png")) entries[entry.name] = data
                    }
                }
            } catch (e: BrushImportError) {
                throw e
            } catch (_: Exception) {
                throw BrushImportError(BrushProblem.Damaged)
            }
            val text = entries["brush.json"] ?: throw BrushImportError(BrushProblem.NotBrush)
            val json = try { JSONObject(String(text, Charsets.UTF_8)) } catch (_: Exception) { throw BrushImportError(BrushProblem.Damaged) }
            if (json.optString("format") != "absentmotion-brush") throw BrushImportError(BrushProblem.NotBrush)
            if (json.optInt("version", 0) !in 1..1) throw BrushImportError(BrushProblem.Unsupported)
            val name = json.optString("name").trim().take(80).ifEmpty { throw BrushImportError(BrushProblem.Damaged) }
            fun number(key: String, fallback: Float, lo: Float, hi: Float) = json.optDouble(key, fallback.toDouble()).toFloat().takeIf { it.isFinite() }?.coerceIn(lo, hi) ?: fallback
            fun image(key: String) = entries[key]?.also { if (it.size > ImageMaxBytes || !pngFits(it)) throw BrushImportError(BrushProblem.Damaged) }
            return CustomBrush(
                name, json.optString("creator").trim().take(80), number("hardness", 1f, 0f, 1f), number("minSize", 0f, 0f, 1f), number("curve", 1f, 0.1f, 5f),
                number("spacing", 0.1f, 0f, 2f), number("flow", 1f, 0.01f, 1f), number("fade", 0f, 0f, 1f), number("grain", 0f, 0f, 1f), number("grainSize", 1f, 0.05f, 1000f),
                image("tip.png"), image("texture.png"), "AbsentMotion",
            )
        }
    }
}

internal fun imageKey(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }

internal fun pngFits(bytes: ByteArray): Boolean {
    if (bytes.size < 24 || bytes[0] != 0x89.toByte() || bytes[1] != 'P'.code.toByte() || bytes[2] != 'N'.code.toByte() || bytes[3] != 'G'.code.toByte()) return false
    fun int(at: Int) = (bytes[at].toInt() and 255 shl 24) or (bytes[at + 1].toInt() and 255 shl 16) or (bytes[at + 2].toInt() and 255 shl 8) or (bytes[at + 3].toInt() and 255)
    return int(16) in 1..ImageMaxSide && int(20) in 1..ImageMaxSide
}

internal fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
        if (out.size() > limit) throw BrushImportError(BrushProblem.TooLarge)
    }
    return out.toByteArray()
}
