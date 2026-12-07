package app.absentmotion.export

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Whether an AVC packet carries its own SPS or PPS, without copying the packet out of the codec buffer. */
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

internal fun cropAvcSps(nal: ByteArray, width: Int, height: Int): ByteArray {
    val bits = buildString {
        var zeros = 0
        for (byte in nal) {
            val value = byte.toInt() and 255
            if (zeros == 2 && value == 3) {
                zeros = 0
                continue
            }
            append(value.toString(2).padStart(8, '0'))
            zeros = if (value == 0) zeros + 1 else 0
        }
    }.trimEnd('0')
    var at = 8
    fun read(size: Int) = bits.substring(at, at + size).toInt(2).also { at += size }
    fun unsigned(): Int {
        val zeros = bits.indexOf('1', at) - at
        require(zeros in 0..29)
        at += zeros
        return read(zeros + 1) - 1
    }
    fun signed(): Int = unsigned().let { if (it and 1 == 0) -(it / 2) else (it + 1) / 2 }
    val profile = read(8)
    at += 16
    unsigned()
    var chroma = 1
    if (profile in extendedProfiles) {
        val chromaFormat = unsigned()
        chroma = if (chromaFormat == 3 && read(1) == 1) 0 else chromaFormat
        unsigned()
        unsigned()
        at++
        if (read(1) == 1) {
            repeat(if (chromaFormat == 3) 12 else 8) { list ->
                if (read(1) == 1) {
                    var last = 8
                    var next = 8
                    repeat(if (list < 6) 16 else 64) {
                        if (next != 0) next = (last + signed()) and 255
                        if (next != 0) last = next
                    }
                }
            }
        }
    }
    unsigned()
    when (unsigned()) {
        0 -> unsigned()
        1 -> {
            at++
            signed()
            signed()
            repeat(unsigned()) { signed() }
        }
    }
    unsigned()
    at++
    val codedWidth = (unsigned() + 1) * 16
    val heightInMapUnits = unsigned() + 1
    val fields = 2 - read(1)
    if (fields == 2) at++
    at++
    val cropStart = at
    val old = if (read(1) == 1) List(4) { unsigned() } else listOf(0, 0, 0, 0)
    val unitX = if (chroma in 1..2) 2 else 1
    val unitY = fields * if (chroma == 1) 2 else 1
    val horizontal = codedWidth - width
    val vertical = heightInMapUnits * 16 * fields - height
    require(horizontal >= 0 && vertical >= 0 && horizontal % unitX == 0 && vertical % unitY == 0)
    val right = horizontal / unitX - old[0]
    val bottom = vertical / unitY - old[2]
    require(right >= 0 && bottom >= 0)
    if (right == old[1] && bottom == old[3]) return nal

    val cropped = buildString {
        append(bits, 0, cropStart)
        append('1')
        for (offset in listOf(old[0], right, old[2], bottom)) {
            val value = (offset + 1).toString(2)
            repeat(value.length - 1) { append('0') }
            append(value)
        }
        append(bits, at, bits.length)
        while (length % 8 != 0) append('0')
    }
    return ByteArrayOutputStream().apply {
        var zeros = 0
        for (i in cropped.indices step 8) {
            val value = cropped.substring(i, i + 8).toInt(2)
            if (zeros == 2 && value <= 3) {
                write(3)
                zeros = 0
            }
            write(value)
            zeros = if (value == 0) zeros + 1 else 0
        }
    }.toByteArray()
}
