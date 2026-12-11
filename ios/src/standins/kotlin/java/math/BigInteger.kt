package java.math

private const val M = 0xFFFFFFFFL

class BigInteger private constructor(private val sign: Int, private val mag: IntArray) : Comparable<BigInteger> {
    constructor(signum: Int, magnitude: ByteArray) : this(signum, fromBytes(magnitude)) {
        require(signum in -1..1 && (signum != 0 || mag.isEmpty())) { "bad signum" }
    }

    constructor(value: String, radix: Int = 10) : this(parse(value, radix))

    private constructor(other: BigInteger) : this(other.sign, other.mag)

    private fun of(s: Int, m: IntArray): BigInteger = make(s, m)

    fun signum(): Int = if (mag.isEmpty()) 0 else sign

    fun negate(): BigInteger = of(-signum(), mag)
    fun abs(): BigInteger = if (signum() < 0) negate() else this

    operator fun unaryMinus(): BigInteger = negate()

    operator fun plus(other: BigInteger): BigInteger = when {
        other.signum() == 0 -> this
        signum() == 0 -> other
        signum() == other.signum() -> of(signum(), addMag(mag, other.mag))
        else -> when (val c = cmpMag(mag, other.mag)) {
            0 -> ZERO
            else -> if (c > 0) of(signum(), subMag(mag, other.mag)) else of(other.signum(), subMag(other.mag, mag))
        }
    }

    operator fun minus(other: BigInteger): BigInteger = plus(other.negate())
    operator fun times(other: BigInteger): BigInteger = of(signum() * other.signum(), mulMag(mag, other.mag))
    fun add(other: BigInteger) = plus(other)
    fun subtract(other: BigInteger) = minus(other)
    fun multiply(other: BigInteger) = times(other)

    fun divideAndRemainder(other: BigInteger): Array<BigInteger> {
        if (other.signum() == 0) throw ArithmeticException("BigInteger divide by zero")
        val (q, r) = divMag(mag, other.mag)
        return arrayOf(of(signum() * other.signum(), q), of(signum(), r))
    }

    operator fun div(other: BigInteger): BigInteger = divideAndRemainder(other)[0]
    operator fun rem(other: BigInteger): BigInteger = divideAndRemainder(other)[1]
    fun divide(other: BigInteger) = div(other)
    fun remainder(other: BigInteger) = rem(other)

    fun mod(m: BigInteger): BigInteger {
        if (m.signum() <= 0) throw ArithmeticException("BigInteger: modulus not positive")
        val r = rem(m)
        return if (r.signum() < 0) r + m else r
    }

    fun modPow(exponent: BigInteger, m: BigInteger): BigInteger {
        if (m.signum() <= 0) throw ArithmeticException("BigInteger: modulus not positive")
        if (exponent.signum() < 0) return modInverse(m).modPow(exponent.negate(), m)
        var result = ONE.mod(m)
        var base = mod(m)
        for (i in 0 until exponent.bitLength()) {
            if (exponent.testBit(i)) result = result * base % m
            base = base * base % m
        }
        return result
    }

    fun modInverse(m: BigInteger): BigInteger {
        if (m.signum() <= 0) throw ArithmeticException("BigInteger: modulus not positive")
        var r0 = mod(m)
        var r1 = m
        var s0 = ONE
        var s1 = ZERO
        while (r1.signum() != 0) {
            val (q, r) = r0.divideAndRemainder(r1)
            r0 = r1.also { r1 = r }
            s0 = s1.also { s1 = s0 - q * s1 }
        }
        if (r0 != ONE) throw ArithmeticException("BigInteger not invertible.")
        return s0.mod(m)
    }

    fun gcd(other: BigInteger): BigInteger {
        var a = abs()
        var b = other.abs()
        while (b.signum() != 0) a = b.also { b = a % b }
        return a
    }

    fun pow(exponent: Int): BigInteger {
        require(exponent >= 0) { "Negative exponent" }
        var result = ONE
        var base = this
        var e = exponent
        while (e > 0) {
            if (e and 1 == 1) result *= base
            base *= base
            e = e shr 1
        }
        return result
    }

    fun shiftLeft(n: Int): BigInteger = when {
        n < 0 -> shiftRight(-n)
        signum() == 0 || n == 0 -> this
        else -> of(signum(), shlMag(mag, n))
    }

    fun shiftRight(n: Int): BigInteger = when {
        n < 0 -> shiftLeft(-n)
        signum() == 0 || n == 0 -> this
        signum() > 0 -> of(1, shrMag(mag, n))
        else -> (negate() - ONE).shiftRight(n).negate() - ONE
    }

    fun testBit(n: Int): Boolean {
        require(n >= 0) { "Negative bit address" }
        if (signum() < 0) return !(negate() - ONE).testBit(n)
        val word = n ushr 5
        return word < mag.size && (mag[word] ushr (n and 31)) and 1 == 1
    }

    fun setBit(n: Int): BigInteger = if (testBit(n)) this else this + ONE.shiftLeft(n)
    fun clearBit(n: Int): BigInteger = if (testBit(n)) this - ONE.shiftLeft(n) else this
    fun flipBit(n: Int): BigInteger = if (testBit(n)) clearBit(n) else setBit(n)

    fun bitLength(): Int = if (signum() < 0) (negate() - ONE).bitLength() else bitsOf(mag)

    fun toLong(): Long {
        var v = 0L
        for (i in minOf(mag.size, 2) - 1 downTo 0) v = (v shl 32) or (mag[i].toLong() and M)
        return if (signum() < 0) -v else v
    }

    fun toInt(): Int = toLong().toInt()
    fun longValueExact(): Long = if (bitLength() <= 63) toLong() else throw ArithmeticException("BigInteger out of long range")

    fun toByteArray(): ByteArray {
        val length = bitLength() / 8 + 1
        val out = ByteArray(length)
        val twos = if (signum() < 0) ONE.shiftLeft(length * 8) + this else this
        for (i in 0 until length) {
            val word = i / 4
            out[length - 1 - i] = if (word < twos.mag.size) (twos.mag[word] ushr (8 * (i % 4))).toByte() else 0
        }
        return out
    }

    override fun compareTo(other: BigInteger): Int = when {
        signum() != other.signum() -> signum().compareTo(other.signum())
        else -> signum() * cmpMag(mag, other.mag)
    }

    override fun equals(other: Any?): Boolean = other is BigInteger && compareTo(other) == 0
    override fun hashCode(): Int = mag.contentHashCode() * 31 + signum()

    fun toString(radix: Int): String {
        if (signum() == 0) return "0"
        val digits = StringBuilder()
        var m = mag
        while (m.isNotEmpty()) {
            val (q, r) = shortDiv(m, radix.toLong())
            digits.append(r.toInt().digitToChar(radix))
            m = q
        }
        if (signum() < 0) digits.append('-')
        return digits.reverse().toString()
    }

    override fun toString(): String = toString(10)

    companion object {
        val ZERO = BigInteger(0, IntArray(0))
        val ONE = valueOf(1)
        val TWO = valueOf(2)
        val TEN = valueOf(10)

        fun valueOf(value: Long): BigInteger {
            if (value == 0L) return ZERO
            val v = if (value < 0) -value else value
            return make(if (value < 0) -1 else 1, intArrayOf(v.toInt(), (v ushr 32).toInt()))
        }

        private fun make(sign: Int, mag: IntArray): BigInteger {
            val trimmed = trim(mag)
            return BigInteger(if (trimmed.isEmpty()) 0 else sign, trimmed)
        }

        private fun parse(text: String, radix: Int): BigInteger {
            val negative = text.startsWith('-')
            val digits = if (negative || text.startsWith('+')) text.substring(1) else text
            if (digits.isEmpty()) throw NumberFormatException("Zero length BigInteger")
            var mag = IntArray(0)
            for (c in digits) {
                val d = c.digitToIntOrNull(radix) ?: throw NumberFormatException("For input string: \"$text\"")
                mag = addMag(mulMag(mag, intArrayOf(radix)), intArrayOf(d))
            }
            return make(if (negative) -1 else 1, mag)
        }

        private fun fromBytes(bytes: ByteArray): IntArray {
            val out = IntArray((bytes.size + 3) / 4)
            for (i in bytes.indices) {
                val at = bytes.size - 1 - i
                out[i / 4] = out[i / 4] or ((bytes[at].toInt() and 0xFF) shl (8 * (i % 4)))
            }
            return trim(out)
        }

        private fun trim(a: IntArray): IntArray {
            var n = a.size
            while (n > 0 && a[n - 1] == 0) n--
            return if (n == a.size) a else a.copyOf(n)
        }

        private fun bitsOf(a: IntArray): Int = if (a.isEmpty()) 0 else (a.size - 1) * 32 + (32 - a.last().countLeadingZeroBits())

        private fun cmpMag(a: IntArray, b: IntArray): Int {
            if (a.size != b.size) return a.size.compareTo(b.size)
            for (i in a.indices.reversed()) {
                val x = a[i].toLong() and M
                val y = b[i].toLong() and M
                if (x != y) return x.compareTo(y)
            }
            return 0
        }

        private fun addMag(a: IntArray, b: IntArray): IntArray {
            val out = IntArray(maxOf(a.size, b.size) + 1)
            var carry = 0L
            for (i in 0 until out.size - 1) {
                val s = (a.getOrElse(i) { 0 }.toLong() and M) + (b.getOrElse(i) { 0 }.toLong() and M) + carry
                out[i] = s.toInt()
                carry = s ushr 32
            }
            out[out.size - 1] = carry.toInt()
            return trim(out)
        }

        private fun subMag(a: IntArray, b: IntArray): IntArray {
            val out = IntArray(a.size)
            var borrow = 0L
            for (i in a.indices) {
                val d = (a[i].toLong() and M) - (b.getOrElse(i) { 0 }.toLong() and M) - borrow
                out[i] = d.toInt()
                borrow = if (d < 0) 1 else 0
            }
            return trim(out)
        }

        private fun mulMag(a: IntArray, b: IntArray): IntArray {
            if (a.isEmpty() || b.isEmpty()) return IntArray(0)
            val out = IntArray(a.size + b.size)
            for (i in a.indices) {
                val x = a[i].toLong() and M
                var carry = 0L
                for (j in b.indices) {
                    val t = (x * (b[j].toLong() and M)).toULong() + (out[i + j].toLong() and M).toULong() + carry.toULong()
                    out[i + j] = t.toInt()
                    carry = (t shr 32).toLong()
                }
                out[i + b.size] = carry.toInt()
            }
            return trim(out)
        }

        private fun shlMag(a: IntArray, n: Int): IntArray {
            val words = n ushr 5
            val bits = n and 31
            val out = IntArray(a.size + words + 1)
            for (i in a.indices) {
                val v = a[i].toLong() and M
                out[i + words] = out[i + words] or (v shl bits).toInt()
                if (bits != 0) out[i + words + 1] = (v ushr (32 - bits)).toInt()
            }
            return trim(out)
        }

        private fun shrMag(a: IntArray, n: Int): IntArray {
            val words = n ushr 5
            val bits = n and 31
            if (words >= a.size) return IntArray(0)
            val out = IntArray(a.size - words)
            for (i in out.indices) {
                val low = (a[i + words].toLong() and M) ushr bits
                val high = if (bits != 0 && i + words + 1 < a.size) (a[i + words + 1].toLong() and M) shl (32 - bits) else 0L
                out[i] = (low or high).toInt()
            }
            return trim(out)
        }

        private fun shortDiv(a: IntArray, d: Long): Pair<IntArray, Long> {
            val q = IntArray(a.size)
            var r = 0uL
            val divisor = d.toULong()
            for (i in a.indices.reversed()) {
                val cur = (r shl 32) or (a[i].toLong() and M).toULong()
                q[i] = (cur / divisor).toInt()
                r = cur % divisor
            }
            return trim(q) to r.toLong()
        }

        private fun divMag(u: IntArray, v: IntArray): Pair<IntArray, IntArray> {
            if (cmpMag(u, v) < 0) return IntArray(0) to u
            if (v.size == 1) {
                val (q, r) = shortDiv(u, v[0].toLong() and M)
                return q to trim(intArrayOf(r.toInt()))
            }
            val n = v.size
            val m = u.size
            val s = v[n - 1].countLeadingZeroBits()
            val vn = IntArray(n)
            for (i in n - 1 downTo 1) vn[i] = if (s == 0) v[i] else (v[i] shl s) or (v[i - 1] ushr (32 - s))
            vn[0] = v[0] shl s
            val un = IntArray(m + 1)
            un[m] = if (s == 0) 0 else u[m - 1] ushr (32 - s)
            for (i in m - 1 downTo 1) un[i] = if (s == 0) u[i] else (u[i] shl s) or (u[i - 1] ushr (32 - s))
            un[0] = u[0] shl s
            val q = IntArray(m - n + 1)
            val b = 1uL shl 32
            val top = vn[n - 1].toLong().and(M).toULong()
            val next = vn[n - 2].toLong().and(M).toULong()
            for (j in m - n downTo 0) {
                val num = (un[j + n].toLong().and(M).toULong() shl 32) or un[j + n - 1].toLong().and(M).toULong()
                var qhat = num / top
                var rhat = num - qhat * top
                while (qhat >= b || qhat * next > (rhat shl 32) + un[j + n - 2].toLong().and(M).toULong()) {
                    qhat--
                    rhat += top
                    if (rhat >= b) break
                }
                var borrow = 0L
                for (i in 0 until n) {
                    val p = qhat * vn[i].toLong().and(M).toULong()
                    val t = (un[i + j].toLong() and M) - borrow - (p and 0xFFFFFFFFuL).toLong()
                    un[i + j] = t.toInt()
                    borrow = (p shr 32).toLong() - (t shr 32)
                }
                val t = (un[j + n].toLong() and M) - borrow
                un[j + n] = t.toInt()
                q[j] = qhat.toInt()
                if (t < 0) {
                    q[j]--
                    var carry = 0L
                    for (i in 0 until n) {
                        val sum = (un[i + j].toLong() and M) + (vn[i].toLong() and M) + carry
                        un[i + j] = sum.toInt()
                        carry = sum ushr 32
                    }
                    un[j + n] = un[j + n] + carry.toInt()
                }
            }
            val r = IntArray(n)
            for (i in 0 until n) r[i] = if (s == 0) un[i] else (un[i] ushr s) or (un[i + 1] shl (32 - s))
            return trim(q) to trim(r)
        }
    }
}
