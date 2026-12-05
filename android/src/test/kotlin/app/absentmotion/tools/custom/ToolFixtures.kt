package app.absentmotion.tools.custom

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater

internal class RawEntry(val name: String, val data: ByteArray, val mode: Int = 0x81A4, val localName: String = name, val deflate: Boolean = false, val flags: Int = 0, val declaredSize: Int? = null)

internal fun rawZip(entries: List<RawEntry>): ByteArray {
    val out = ByteArrayOutputStream()
    val central = ByteArrayOutputStream()
    fun ByteArrayOutputStream.u16(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF) }
    fun ByteArrayOutputStream.u32(v: Long) { u16((v and 0xFFFF).toInt()); u16(((v ushr 16) and 0xFFFF).toInt()) }
    for (e in entries) {
        val crc = CRC32().apply { update(e.data) }.value
        val body = if (e.deflate) Deflater(9, true).run { setInput(e.data); finish(); val b = ByteArray(e.data.size * 2 + 64); val n = deflate(b); end(); b.copyOf(n) } else e.data
        val offset = out.size().toLong()
        val local = e.localName.toByteArray()
        val name = e.name.toByteArray()
        val method = if (e.deflate) 8 else 0
        val size = (e.declaredSize ?: e.data.size).toLong()
        out.u32(0x04034b50); out.u16(20); out.u16(e.flags); out.u16(method); out.u32(0); out.u32(crc); out.u32(body.size.toLong()); out.u32(size)
        out.u16(local.size); out.u16(0); out.write(local); out.write(body)
        central.u32(0x02014b50); central.u16(0x031E); central.u16(20); central.u16(e.flags); central.u16(method); central.u32(0); central.u32(crc)
        central.u32(body.size.toLong()); central.u32(size); central.u16(name.size); central.u16(0); central.u16(0); central.u16(0); central.u16(0)
        central.u32(e.mode.toLong() shl 16); central.u32(offset); central.write(name)
    }
    val cenStart = out.size().toLong()
    val cen = central.toByteArray()
    out.write(cen)
    out.u32(0x06054b50); out.u16(0); out.u16(0); out.u16(entries.size); out.u16(entries.size); out.u32(cen.size.toLong()); out.u32(cenStart); out.u16(0)
    return out.toByteArray()
}

internal fun zipOf(files: Map<String, ByteArray>) = rawZip(files.map { (k, v) -> RawEntry(k, v, deflate = true) })

internal const val LOGO = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 4L20 20"/></svg>"""

internal fun manifestJson(id: String = "demo", name: String = "Demo", creator: String = "Someone", version: Int = 1, perms: String = "\"media\": true", extra: String = "") =
    """{"id": "$id", "name": "$name", "version": $version, "api": 2, "logo": "logo.svg", "creator": "$creator", "description": "d", "where": ["home", "editor"], "permissions": {$perms}, "inputs": [{"id": "video", "type": "video", "label": "Video"}]$extra}"""

internal fun toolFiles(manifest: String = manifestJson(), source: String = "function run(input, am) { return am.info(input.video) }") =
    linkedMapOf("tool.json" to manifest.toByteArray(), "main.js" to source.toByteArray(), "logo.svg" to LOGO.toByteArray())

internal class TestSigner {
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    val key = TrustKey("unit", Base64.getEncoder().encodeToString(pair.public.encoded))
    val keys = listOf(key)
    val private: PrivateKey get() = pair.private

    fun sign(files: Map<String, ByteArray>, keyId: String = "unit", message: ByteArray = signedMessage(files)): Map<String, ByteArray> {
        val sig = Signature.getInstance("Ed25519").run { initSign(pair.private); update(message); sign() }
        return files.filterKeys { it != SIGNATURE_FILE } + (SIGNATURE_FILE to """{"key": "$keyId", "signature": "${Base64.getEncoder().encodeToString(sig)}"}""".toByteArray())
    }
}

internal fun exampleTool(name: String): Map<String, ByteArray> {
    val dir = File("../testdata/tools/$name")
    return dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes() }
}

internal val ExampleTools = listOf("text-physics", "background-gradient", "haptics-demo", "build-timer")
