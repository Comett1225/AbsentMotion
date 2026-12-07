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
        val versions = list(id)
        val newest = versions.firstOrNull()
        val time = now()
        val last = newest?.time?.takeIf { it <= time } ?: written[id]
        if (newest != null && (last != null && time - last in 0 until minGapMs || runCatching { same(newest.file) }.getOrDefault(false))) return false
        var name = maxOf(time, (newest?.time ?: 0) + 1)
        while (File(dir(id), "$name.xml").exists()) name++
        val target = File(dir(id), "$name.xml")
        write(target)
        if (written.size > 512) written.clear()
        written[id] = time
        prune(id, versions + Version(target, name))
        return true
    }

    @Synchronized
    fun keepDamaged(id: String, text: String) = writeAtomically(File(dir(id), "${now()}.damaged"), text)

    @Synchronized
    internal fun keepDamaged(id: String, source: File) =
        writeFileAtomically(File(dir(id), "${now()}.damaged")) { out -> source.inputStream().use { it.copyTo(out) } }

    fun prune(id: String) = prune(id, list(id))

    private fun prune(id: String, all: List<Version>) {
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
    inputStream().buffered(1 shl 16).use { source ->
        val input = ByteArray(1 shl 16)
        val output = ByteArray(1 shl 16)
        var used = 0
        fun flush() {
            if (used > 0) {
                out.write(output, 0, used)
                used = 0
            }
        }
        fun emit(byte: Byte) {
            if (used == output.size) flush()
            output[used++] = byte
        }
        val pending = ByteArray(StampPrefix.size)
        var pendingLength = 0
        var skipping = false
        var removed = false
        while (true) {
            val read = source.read(input)
            if (read < 0) break
            var i = 0
            while (i < read) {
                val byte = input[i]
                if (skipping) {
                    if (byte.toInt() == '"'.code) {
                        skipping = false
                        removed = true
                    }
                    i++
                    continue
                }
                if (removed) {
                    emit(byte)
                    i++
                    continue
                }
                if (pendingLength > 0) {
                    if (byte == StampPrefix[pendingLength]) {
                        pending[pendingLength++] = byte
                        i++
                        if (pendingLength == pending.size) {
                            pendingLength = 0
                            skipping = true
                        }
                        continue
                    }
                    for (j in 0 until pendingLength) emit(pending[j])
                    pendingLength = 0
                }
                if (byte == StampPrefix[0]) {
                    pending[0] = byte
                    pendingLength = 1
                    i++
                } else {
                    emit(byte)
                    i++
                }
            }
        }
        for (j in 0 until pendingLength) emit(pending[j])
        flush()
    }
}
