@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, ExperimentalUnsignedTypes::class)

package java.security

import java.io.FilterInputStream
import java.io.InputStream
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5_CTX
import platform.CoreCrypto.CC_MD5_Final
import platform.CoreCrypto.CC_MD5_Init
import platform.CoreCrypto.CC_MD5_Update
import platform.CoreCrypto.CC_SHA1_CTX
import platform.CoreCrypto.CC_SHA1_Final
import platform.CoreCrypto.CC_SHA1_Init
import platform.CoreCrypto.CC_SHA1_Update
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.CoreCrypto.CC_SHA512_CTX
import platform.CoreCrypto.CC_SHA512_Final
import platform.CoreCrypto.CC_SHA512_Init
import platform.CoreCrypto.CC_SHA512_Update
import platform.posix.arc4random_buf

open class GeneralSecurityException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)
class NoSuchAlgorithmException(message: String? = null) : GeneralSecurityException(message)
class InvalidKeyException(message: String? = null) : GeneralSecurityException(message)

abstract class MessageDigest internal constructor(val algorithm: String) {
    abstract fun update(input: ByteArray, offset: Int, len: Int)
    fun update(input: ByteArray) = update(input, 0, input.size)
    fun update(b: Byte) = update(byteArrayOf(b), 0, 1)
    abstract fun digest(): ByteArray
    fun digest(input: ByteArray): ByteArray {
        update(input)
        return digest()
    }
    abstract fun reset()
    abstract val digestLength: Int

    private class Sha256 : MessageDigest("SHA-256") {
        private val ctx = nativeHeap.alloc<CC_SHA256_CTX>().also { CC_SHA256_Init(it.ptr) }
        @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
        private val cleaner = kotlin.native.ref.createCleaner(ctx) { nativeHeap.free(it.rawPtr) }
        override val digestLength = 32
        override fun update(input: ByteArray, offset: Int, len: Int) {
            checkRange(input.size, offset, len)
            if (len > 0) input.usePinned { CC_SHA256_Update(ctx.ptr, it.addressOf(offset), len.convert()) }
        }
        override fun digest(): ByteArray = UByteArray(32).also { out ->
            out.usePinned { CC_SHA256_Final(it.addressOf(0), ctx.ptr) }
            CC_SHA256_Init(ctx.ptr)
        }.toByteArray()
        override fun reset() {
            CC_SHA256_Init(ctx.ptr)
        }
    }

    private class Sha512 : MessageDigest("SHA-512") {
        private val ctx = nativeHeap.alloc<CC_SHA512_CTX>().also { CC_SHA512_Init(it.ptr) }
        @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
        private val cleaner = kotlin.native.ref.createCleaner(ctx) { nativeHeap.free(it.rawPtr) }
        override val digestLength = 64
        override fun update(input: ByteArray, offset: Int, len: Int) {
            checkRange(input.size, offset, len)
            if (len > 0) input.usePinned { CC_SHA512_Update(ctx.ptr, it.addressOf(offset), len.convert()) }
        }
        override fun digest(): ByteArray = UByteArray(64).also { out ->
            out.usePinned { CC_SHA512_Final(it.addressOf(0), ctx.ptr) }
            CC_SHA512_Init(ctx.ptr)
        }.toByteArray()
        override fun reset() {
            CC_SHA512_Init(ctx.ptr)
        }
    }

    private class Sha1 : MessageDigest("SHA-1") {
        private val ctx = nativeHeap.alloc<CC_SHA1_CTX>().also { CC_SHA1_Init(it.ptr) }
        @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
        private val cleaner = kotlin.native.ref.createCleaner(ctx) { nativeHeap.free(it.rawPtr) }
        override val digestLength = 20
        override fun update(input: ByteArray, offset: Int, len: Int) {
            checkRange(input.size, offset, len)
            if (len > 0) input.usePinned { CC_SHA1_Update(ctx.ptr, it.addressOf(offset), len.convert()) }
        }
        override fun digest(): ByteArray = UByteArray(20).also { out ->
            out.usePinned { CC_SHA1_Final(it.addressOf(0), ctx.ptr) }
            CC_SHA1_Init(ctx.ptr)
        }.toByteArray()
        override fun reset() {
            CC_SHA1_Init(ctx.ptr)
        }
    }

    private class Md5 : MessageDigest("MD5") {
        private val ctx = nativeHeap.alloc<CC_MD5_CTX>().also { CC_MD5_Init(it.ptr) }
        @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
        private val cleaner = kotlin.native.ref.createCleaner(ctx) { nativeHeap.free(it.rawPtr) }
        override val digestLength = 16
        override fun update(input: ByteArray, offset: Int, len: Int) {
            checkRange(input.size, offset, len)
            if (len > 0) input.usePinned { CC_MD5_Update(ctx.ptr, it.addressOf(offset), len.convert()) }
        }
        override fun digest(): ByteArray = UByteArray(16).also { out ->
            out.usePinned { CC_MD5_Final(it.addressOf(0), ctx.ptr) }
            CC_MD5_Init(ctx.ptr)
        }.toByteArray()
        override fun reset() {
            CC_MD5_Init(ctx.ptr)
        }
    }

    companion object {
        private fun checkRange(size: Int, offset: Int, len: Int) {
            if (offset < 0 || len < 0 || len > size - offset) throw IndexOutOfBoundsException()
        }

        fun getInstance(algorithm: String): MessageDigest = when (algorithm.uppercase()) {
            "SHA-256", "SHA256" -> Sha256()
            "SHA-512", "SHA512" -> Sha512()
            "SHA-1", "SHA1" -> Sha1()
            "MD5" -> Md5()
            else -> throw NoSuchAlgorithmException(algorithm)
        }

        fun isEqual(a: ByteArray?, b: ByteArray?): Boolean {
            if (a == null || b == null || a.size != b.size) return a === b
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
            return diff == 0
        }
    }
}

class DigestInputStream(input: InputStream, val messageDigest: MessageDigest) : FilterInputStream(input) {
    override fun read(): Int = super.read().also { if (it >= 0) messageDigest.update(it.toByte()) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) messageDigest.update(b, off, it) }
}

open class SecureRandom : kotlin.random.Random() {
    override fun nextBits(bitCount: Int): Int = nextInt().ushr(32 - bitCount) and (if (bitCount == 0) 0 else -1)
    override fun nextInt(): Int = ByteArray(4).also { nextBytes(it) }.let { (it[0].toInt() and 0xff shl 24) or (it[1].toInt() and 0xff shl 16) or (it[2].toInt() and 0xff shl 8) or (it[3].toInt() and 0xff) }
    override fun nextBytes(array: ByteArray): ByteArray {
        if (array.isNotEmpty()) array.usePinned { arc4random_buf(it.addressOf(0), array.size.convert()) }
        return array
    }
}

class DigestOutputStream(private val out: java.io.OutputStream, val messageDigest: MessageDigest) : java.io.OutputStream() {
    override fun write(b: Int) {
        messageDigest.update(b.toByte())
        out.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        messageDigest.update(b, off, len)
        out.write(b, off, len)
    }

    override fun flush() = out.flush()
    override fun close() = out.close()
}
