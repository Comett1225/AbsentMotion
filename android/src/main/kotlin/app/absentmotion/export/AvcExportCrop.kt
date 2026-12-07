package app.absentmotion.export

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

internal fun hasAvcParameterSets(data: ByteBuffer, offset: Int, size: Int): Boolean {
    val end = minOf(offset + size, data.capacity())
    if (end <= offset) return false
    val view = data.duplicate().apply { clear(); limit(end) }
    var at = offset
    while (at + 3 < end) {
        if (view.get(at).toInt() == 0 && view.get(at + 1).toInt() == 0 && view.get(at + 2).toInt() == 1) {
            val type = view.get(at + 3).toInt() and 31
            if (type == 7 || type == 8) return true
            at += 3
        } else at++
    }
    return false
}

internal fun cropAvcParameterSets(data: ByteArray, width: Int, height: Int): ByteArray? {
    val units = NalUnits.split(data)
    if (units.none { it[0].toInt() and 31 == 7 }) return null
    return ByteArrayOutputStream().apply {
        for (unit in units) {
            write(byteArrayOf(0, 0, 0, 1))
            write(if (unit[0].toInt() and 31 == 7) cropAvcSps(unit, width, height) else unit)
        }
    }.toByteArray()
}

private val extendedProfiles = setOf(44, 83, 86, 100, 110, 118, 122, 128, 134, 135, 138, 139, 144, 244)

private class BitReader(nal: ByteArray) {
    private val data: ByteArray
    private var at = 0
    private var end: Int

    init {
        val rbsp = ByteArrayOutputStream(nal.size)
        var zeros = 0
        for (byte in nal) {
            val value = byte.toInt() and 255
            if (zeros == 2 && value == 3) {
                zeros = 0
                continue
            }
            rbsp.write(value)
            zeros = if (value == 0) zeros + 1 else 0
        }
        val bytes = rbsp.toByteArray()
        var last = bytes.size * 8 - 1
        while (last >= 0 && (bytes[last ushr 3].toInt() ushr (7 - (last and 7)) and 1) == 0) last--
        data = bytes
        end = last + 1
    }

    val position: Int get() = at
    val length: Int get() = end

    fun bitAt(index: Int): Int = (data[index ushr 3].toInt() ushr (7 - (index and 7))) and 1

    fun read(size: Int): Int {
        var value = 0
        repeat(size) {
            require(at < end)
            value = (value shl 1) or bitAt(at)
            at++
        }
        return value
    }

    fun skip(size: Int) { at += size }

    fun unsigned(): Int {
        var zeros = 0
        while (read(1) == 0) {
            zeros++
            require(zeros <= 29)
        }
        return if (zeros == 0) 0 else read(zeros) + (1 shl zeros) - 1
    }

    fun signed(): Int = unsigned().let { if (it and 1 == 0) -(it / 2) else (it + 1) / 2 }
}

private class BitWriter {
    private val out = ByteArrayOutputStream()
    private var current = 0
    private var filled = 0

    fun bit(value: Int) {
        current = (current shl 1) or (value and 1)
        if (++filled == 8) {
            out.write(current)
            current = 0
            filled = 0
        }
    }

    fun bits(value: Int, count: Int) {
        for (shift in count - 1 downTo 0) bit(value ushr shift)
    }

    fun copy(reader: BitReader, from: Int, to: Int) {
        for (index in from until to) bit(reader.bitAt(index))
    }

    fun toByteArray(): ByteArray {
        if (filled > 0) {
            out.write(current shl (8 - filled))
            current = 0
            filled = 0
        }
        return out.toByteArray()
    }
}

private fun escapeAvcRbsp(rbsp: ByteArray): ByteArray = ByteArrayOutputStream().apply {
    var zeros = 0
    for (byte in rbsp) {
        val value = byte.toInt() and 255
        if (zeros == 2 && value <= 3) {
            write(3)
            zeros = 0
        }
        write(value)
        zeros = if (value == 0) zeros + 1 else 0
    }
}.toByteArray()

internal fun cropAvcSps(nal: ByteArray, width: Int, height: Int): ByteArray {
    val reader = BitReader(nal)
    reader.skip(8)
    val profile = reader.read(8)
    reader.skip(16)
    reader.unsigned()
    var chroma = 1
    if (profile in extendedProfiles) {
        val chromaFormat = reader.unsigned()
        chroma = if (chromaFormat == 3 && reader.read(1) == 1) 0 else chromaFormat
        reader.unsigned()
        reader.unsigned()
        reader.skip(1)
        if (reader.read(1) == 1) {
            repeat(if (chromaFormat == 3) 12 else 8) { list ->
                if (reader.read(1) == 1) {
                    var last = 8
                    var next = 8
                    repeat(if (list < 6) 16 else 64) {
                        if (next != 0) next = (last + reader.signed()) and 255
                        if (next != 0) last = next
                    }
                }
            }
        }
    }
    reader.unsigned()
    when (reader.unsigned()) {
        0 -> reader.unsigned()
        1 -> {
            reader.skip(1)
            reader.signed()
            reader.signed()
            repeat(reader.unsigned()) { reader.signed() }
        }
    }
    reader.unsigned()
    reader.skip(1)
    val codedWidth = (reader.unsigned() + 1) * 16
    val heightInMapUnits = reader.unsigned() + 1
    val fields = 2 - reader.read(1)
    if (fields == 2) reader.skip(1)
    reader.skip(1)
    val cropStart = reader.position
    val old = if (reader.read(1) == 1) List(4) { reader.unsigned() } else listOf(0, 0, 0, 0)
    val unitX = if (chroma in 1..2) 2 else 1
    val unitY = fields * if (chroma == 1) 2 else 1
    val horizontal = codedWidth - width
    val vertical = heightInMapUnits * 16 * fields - height
    require(horizontal >= 0 && vertical >= 0 && horizontal % unitX == 0 && vertical % unitY == 0)
    val right = horizontal / unitX - old[0]
    val bottom = vertical / unitY - old[2]
    require(right >= 0 && bottom >= 0)
    if (right == old[1] && bottom == old[3]) return nal

    val writer = BitWriter()
    writer.copy(reader, 0, cropStart)
    writer.bit(1)
    for (offset in listOf(old[0], right, old[2], bottom)) {
        val value = offset + 1
        val size = 32 - Integer.numberOfLeadingZeros(value)
        repeat(size - 1) { writer.bit(0) }
        writer.bits(value, size)
    }
    writer.copy(reader, reader.position, reader.length)
    return escapeAvcRbsp(writer.toByteArray())
}
