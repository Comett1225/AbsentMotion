@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package javax.crypto

import java.security.GeneralSecurityException
import javax.crypto.spec.SecretKeySpec
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.kCCHmacAlgSHA256

interface Key {
    val algorithm: String
    val encoded: ByteArray
}

interface SecretKey : Key

open class AEADBadTagException(message: String? = null) : GeneralSecurityException(message)
open class BadPaddingException(message: String? = null) : GeneralSecurityException(message)

class Mac private constructor(val algorithm: String) {
    private var key = ByteArray(0)
    private val data = java.io.ByteArrayOutputStream()

    fun init(key: Key) {
        this.key = key.encoded
        data.reset()
    }

    fun update(input: ByteArray) = data.write(input)
    fun update(input: ByteArray, offset: Int, len: Int) = data.write(input, offset, len)
    fun doFinal(input: ByteArray): ByteArray {
        update(input)
        return doFinal()
    }

    fun doFinal(): ByteArray {
        val message = data.toByteArray()
        data.reset()
        val out = ByteArray(32)
        val k = if (key.isEmpty()) ByteArray(1) else key
        val m = if (message.isEmpty()) ByteArray(1) else message
        k.usePinned { kp -> m.usePinned { mp -> out.usePinned { op ->
            CCHmac(kCCHmacAlgSHA256, kp.addressOf(0), key.size.convert(), mp.addressOf(0), message.size.convert(), op.addressOf(0))
        } } }
        return out
    }

    companion object {
        fun getInstance(algorithm: String): Mac = if (algorithm == "HmacSHA256") Mac(algorithm) else throw java.security.NoSuchAlgorithmException(algorithm)
    }
}

class Cipher private constructor(val algorithm: String) {
    fun init(mode: Int, key: Key, spec: Any?) {
        throw UnsupportedOperationException("$algorithm is not available on iOS yet")
    }
    fun init(mode: Int, key: Key) = init(mode, key, null)
    fun updateAAD(aad: ByteArray) = Unit
    fun update(input: ByteArray): ByteArray = throw UnsupportedOperationException(algorithm)
    fun doFinal(input: ByteArray, offset: Int, length: Int): ByteArray = throw UnsupportedOperationException(algorithm)
    fun doFinal(input: ByteArray): ByteArray = throw UnsupportedOperationException(algorithm)
    fun doFinal(): ByteArray = throw UnsupportedOperationException(algorithm)

    companion object {
        const val ENCRYPT_MODE = 1
        const val DECRYPT_MODE = 2
        fun getInstance(algorithm: String): Cipher = Cipher(algorithm)
    }
}
