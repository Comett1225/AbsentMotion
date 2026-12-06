package app.absentmotion.library

import app.absentmotion.model.Scene
import app.absentmotion.model.writeUtf8
import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

class ProjectVersions(private val root: File, private val now: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    data class Version(val file: File, val time: Long) {
        val thumbnail: File get() = File(file.parentFile, "$time.png")
    }

    fun dir(id: String) = root.child(id)

    fun list(id: String): List<Version> = dir(id).listFiles { f -> f.extension == "xml" }.orEmpty()
        .mapNotNull { f -> f.nameWithoutExtension.toLongOrNull()?.let { Version(f, it) } }
        .sortedByDescending { it.time }

    private val written = HashMap<String, Long>()

    @Synchronized
    fun snapshot(id: String, xml: String, minGapMs: Long = 0): Boolean =
        !xml.isBlank() && snapshot(id, minGapMs, { sameScene(it.readText(), xml) }) { writeAtomically(it, xml) }

    @Synchronized
    fun snapshot(id: String, scene: Scene, minGapMs: Long = 0): Boolean =
        snapshot(id, minGapMs, { previous ->
            previous.sceneDigest().contentEquals(sceneDigest { out ->
                out.writeUtf8(scene.node.with("modifiedTime", null)::writeXml)
            })
        }) { writeAtomically(it, write = scene::writeXml) }

    @Synchronized
    internal fun snapshotFile(id: String, source: File): Boolean =
        source.isFile && source.length() > 0 && snapshot(id, 0, { sameSceneFiles(it, source) }) { version ->
            writeFileAtomically(version) { out -> source.inputStream().use { it.copyTo(out) } }
        }

    private fun snapshot(id: String, minGapMs: Long, same: (File) -> Boolean, write: (File) -> Unit): Boolean {
        val newest = list(id).firstOrNull()
        val time = now()
        val last = newest?.time?.takeIf { it <= time } ?: written[id]
        if (newest != null && (last != null && time - last in 0 until minGapMs || runCatching { same(newest.file) }.getOrDefault(false))) return false
        var name = maxOf(time, (newest?.time ?: 0) + 1)
        while (File(dir(id), "$name.xml").exists()) name++
        write(File(dir(id), "$name.xml"))
        if (written.size > 512) written.clear()
        written[id] = time
        prune(id)
        return true
    }

    @Synchronized
    fun keepDamaged(id: String, text: String) = writeAtomically(File(dir(id), "${now()}.damaged"), text)

    @Synchronized
    internal fun keepDamaged(id: String, source: File) =
        writeFileAtomically(File(dir(id), "${now()}.damaged")) { out -> source.inputStream().use { it.copyTo(out) } }

    fun prune(id: String) {
        val all = list(id)
        val keep = retained(all.map { it.time }, now(), zone())
        all.filter { it.time !in keep }.forEach { it.file.delete(); it.thumbnail.delete() }
    }

    fun delete(id: String) {
        dir(id).deleteRecursively()
    }

    companion object {
        const val NEWEST = 20
        const val DAYS = 7L
    }
}

internal fun retained(times: List<Long>, now: Long, zone: ZoneId, newest: Int = ProjectVersions.NEWEST, days: Long = ProjectVersions.DAYS): Set<Long> {
    fun day(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    val first = day(now).minusDays(days - 1)
    val sorted = times.sortedDescending()
    val daily = sorted.filter { !day(it).isBefore(first) }.groupBy(::day).values.map { it.first() }
    return (sorted.take(newest) + daily).toSet()
}

private val Stamp = Regex(""" modifiedTime="[^"]*"""")

internal fun sameScene(a: String, b: String): Boolean = a == b || Stamp.replaceFirst(a, "") == Stamp.replaceFirst(b, "")

internal fun sameSceneFiles(a: File, b: File): Boolean =
    a.isFile && b.isFile && a.sceneDigest().contentEquals(b.sceneDigest())

private fun sceneDigest(write: (OutputStream) -> Unit): ByteArray {
    val hash = MessageDigest.getInstance("SHA-256")
    val sink = object : OutputStream() {
        override fun write(value: Int) {}
        override fun write(bytes: ByteArray, offset: Int, length: Int) {}
    }
    write(DigestOutputStream(sink, hash))
    return hash.digest()
}

private val StampPrefix = " modifiedTime=\"".toByteArray()

private fun File.sceneDigest(): ByteArray = sceneDigest { out ->
    inputStream().buffered().use { source ->
        var matched = 0
        while (true) {
            val byte = source.read()
            if (byte == -1) {
                out.write(StampPrefix, 0, matched)
                break
            }
            if (byte == StampPrefix[matched].toInt()) {
                if (++matched != StampPrefix.size) continue
                var next = source.read()
                while (next != -1 && next != '"'.code) next = source.read()
                source.copyTo(out)
                break
            }
            out.write(StampPrefix, 0, matched)
            matched = if (byte == StampPrefix[0].toInt()) 1 else 0
            if (matched == 0) out.write(byte)
        }
    }
}
