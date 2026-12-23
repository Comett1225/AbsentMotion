package java.nio.charset

open class CharacterCodingException : java.io.IOException()
class UnsupportedCharsetException(name: String) : IllegalArgumentException(name)

class Charset internal constructor(private val canonical: String) {
    fun name(): String = canonical
    fun newDecoder(): CharsetDecoder = CharsetDecoder(this)
    fun displayName(): String = canonical
    override fun toString(): String = canonical
    override fun equals(other: Any?): Boolean = other is Charset && other.canonical == canonical
    override fun hashCode(): Int = canonical.hashCode()

    fun encode(text: String): ByteArray = when (canonical) {
        "UTF-8" -> text.encodeToByteArray()
        "US-ASCII" -> ByteArray(text.length) { i -> text[i].code.let { if (it < 0x80) it.toByte() else '?'.code.toByte() } }
        "ISO-8859-1" -> ByteArray(text.length) { i -> text[i].code.let { if (it < 0x100) it.toByte() else '?'.code.toByte() } }
        "UTF-16", "UTF-16BE" -> {
            val prefix = if (canonical == "UTF-16") 2 else 0
            ByteArray(prefix + text.length * 2).also { out ->
                if (prefix > 0) {
                    out[0] = 0xFE.toByte()
                    out[1] = 0xFF.toByte()
                }
                text.forEachIndexed { i, c ->
                    out[prefix + 2 * i] = (c.code shr 8).toByte()
                    out[prefix + 2 * i + 1] = c.code.toByte()
                }
            }
        }
        "UTF-16LE" -> ByteArray(text.length * 2).also { out ->
            text.forEachIndexed { i, c ->
                out[2 * i] = c.code.toByte()
                out[2 * i + 1] = (c.code shr 8).toByte()
            }
        }
        else -> throw UnsupportedCharsetException(canonical)
    }

    fun decode(bytes: ByteArray, offset: Int, length: Int): String = when (canonical) {
        "UTF-8" -> bytes.decodeToString(offset, offset + length)
        "US-ASCII" -> CharArray(length) { i -> (bytes[offset + i].toInt() and 0xff).let { if (it < 0x80) it.toChar() else '\uFFFD' } }.concatToString()
        "ISO-8859-1" -> CharArray(length) { i -> (bytes[offset + i].toInt() and 0xff).toChar() }.concatToString()
        "UTF-16", "UTF-16BE", "UTF-16LE" -> {
            var start = offset
            var little = canonical == "UTF-16LE"
            if (canonical == "UTF-16" && length >= 2) {
                val b0 = bytes[offset].toInt() and 0xff
                val b1 = bytes[offset + 1].toInt() and 0xff
                if (b0 == 0xFF && b1 == 0xFE) { little = true; start += 2 } else if (b0 == 0xFE && b1 == 0xFF) start += 2
            }
            val n = (offset + length - start) / 2
            CharArray(n) { i ->
                val a = bytes[start + 2 * i].toInt() and 0xff
                val b = bytes[start + 2 * i + 1].toInt() and 0xff
                (if (little) (b shl 8) or a else (a shl 8) or b).toChar()
            }.concatToString()
        }
        else -> throw UnsupportedCharsetException(canonical)
    }

    fun safeCut(bytes: ByteArray): Int {
        if (canonical != "UTF-8") return if (canonical.startsWith("UTF-16")) bytes.size - bytes.size % 2 else bytes.size
        var i = bytes.size - 1
        var back = 0
        while (i >= 0 && back < 4 && (bytes[i].toInt() and 0xC0) == 0x80) { i--; back++ }
        if (i < 0) return bytes.size
        val lead = bytes[i].toInt() and 0xff
        val need = when {
            lead < 0x80 -> 1
            lead >= 0xF0 -> 4
            lead >= 0xE0 -> 3
            lead >= 0xC0 -> 2
            else -> 1
        }
        return if (bytes.size - i >= need) bytes.size else i
    }

    companion object {
        fun forName(name: String): Charset = when (name.uppercase().replace("_", "-")) {
            "UTF-8", "UTF8" -> Charsets.UTF_8
            "US-ASCII", "ASCII" -> Charsets.US_ASCII
            "ISO-8859-1", "LATIN1" -> Charsets.ISO_8859_1
            "UTF-16" -> Charsets.UTF_16
            "UTF-16BE" -> Charsets.UTF_16BE
            "UTF-16LE" -> Charsets.UTF_16LE
            else -> throw UnsupportedCharsetException(name)
        }

        fun defaultCharset(): Charset = Charsets.UTF_8
        fun isSupported(name: String): Boolean = runCatching { forName(name) }.isSuccess
    }
}

object StandardCharsets {
    val UTF_8: Charset get() = Charsets.UTF_8
    val US_ASCII: Charset get() = Charsets.US_ASCII
    val ISO_8859_1: Charset get() = Charsets.ISO_8859_1
    val UTF_16: Charset get() = Charsets.UTF_16
    val UTF_16BE: Charset get() = Charsets.UTF_16BE
    val UTF_16LE: Charset get() = Charsets.UTF_16LE
}

class CharsetDecoder internal constructor(private val charset: Charset) {
    fun decode(input: java.nio.ByteBuffer): CharSequence {
        val bytes = ByteArray(input.remaining())
        input.get(bytes)
        return when (charset.name()) {
            "UTF-8" -> bytes.decodeToString(throwOnInvalidSequence = true)
            "US-ASCII" -> {
                if (bytes.any { (it.toInt() and 0x80) != 0 }) throw CharacterCodingException()
                String(bytes, charset)
            }
            else -> String(bytes, charset)
        }
    }
}
