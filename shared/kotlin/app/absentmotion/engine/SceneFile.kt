package app.absentmotion.engine

import app.absentmotion.model.XmlNode
import app.absentmotion.model.writeUtf8
import java.io.ByteArrayOutputStream
import java.io.File

internal const val SceneInMemoryBytes = 8 shl 20

internal class SceneTooBig : RuntimeException()

internal class CappedBytes(private val cap: Int) : ByteArrayOutputStream() {
    override fun write(b: Int) {
        if (count + 1 > cap) throw SceneTooBig()
        super.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (count + len > cap) throw SceneTooBig()
        super.write(b, off, len)
    }
}

internal fun XmlNode.smallSceneBytes(cap: Int = SceneInMemoryBytes): ByteArray? =
    try { CappedBytes(cap).also { it.writeUtf8(::writeXml) }.toByteArray() } catch (e: SceneTooBig) { null }

internal inline fun <T> XmlNode.withSceneFile(cache: File?, read: (File) -> T): T {
    val file = File.createTempFile("scene-", ".xml", cache)
    try {
        file.outputStream().use { it.writeUtf8(::writeXml) }
        return read(file)
    } finally {
        file.delete()
    }
}
