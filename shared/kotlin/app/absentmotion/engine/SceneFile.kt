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

internal fun XmlNode.smallSceneBytes(cap: Int = SceneInMemoryBytes): ByteArray? {
    val heap = Runtime.getRuntime()
    val available = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
    val budget = minOf(cap.toLong(), available / 4).toInt()
    if (budget <= 0) return null
    return try {
        CappedBytes(budget).also { it.writeUtf8(::writeXml) }.toByteArray()
    } catch (_: SceneTooBig) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

internal inline fun <T> XmlNode.withSceneFile(cache: File?, read: (File) -> T): T {
    val file = File.createTempFile("scene-", ".xml", cache)
    try {
        file.outputStream().use { it.writeUtf8(::writeXml) }
        return read(file)
    } finally {
        file.delete()
    }
}
