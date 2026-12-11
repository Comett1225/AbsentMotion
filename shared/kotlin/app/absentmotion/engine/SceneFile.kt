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

internal class SceneParts {
    internal var parts = java.util.IdentityHashMap<XmlNode, ByteArray>()
        private set

    fun join(root: XmlNode, budget: Int): ByteArray? {
        val next = java.util.IdentityHashMap<XmlNode, ByteArray>(root.children.size)
        val head = ByteArrayOutputStream().also { out -> out.writeUtf8 { it.append("<?xml version='1.0' encoding='UTF-8' ?>\n"); root.writeOpenTag(it); it.append(">\n") } }.toByteArray()
        val tail = "</${root.name}>\n".toByteArray()
        var total = head.size.toLong() + tail.size
        for (child in root.children) {
            val bytes = next[child] ?: parts[child] ?: CappedBytes(budget).also { out -> out.writeUtf8 { child.writeAt(it, 1) } }.toByteArray()
            next[child] = bytes
            total += bytes.size
            if (total > budget) throw SceneTooBig()
        }
        val out = ByteArray(total.toInt())
        var at = head.size
        head.copyInto(out)
        for (child in root.children) next.getValue(child).let { it.copyInto(out, at); at += it.size }
        tail.copyInto(out, at)
        parts = next
        return out
    }

    fun clear() { parts = java.util.IdentityHashMap() }
}

internal fun XmlNode.smallSceneBytes(cap: Int = SceneInMemoryBytes, parts: SceneParts? = null): ByteArray? {
    val heap = Runtime.getRuntime()
    val available = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
    val budget = minOf(cap.toLong(), available / 4).toInt()
    if (budget <= 0) return null.also { parts?.clear() }
    return try {
        if (parts != null && children.isNotEmpty()) parts.join(this, budget)
        else CappedBytes(budget).also { it.writeUtf8(::writeXml) }.toByteArray()
    } catch (_: SceneTooBig) {
        null.also { parts?.clear() }
    } catch (_: OutOfMemoryError) {
        null.also { parts?.clear() }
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
