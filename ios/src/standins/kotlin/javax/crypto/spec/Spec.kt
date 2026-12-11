package javax.crypto.spec

import javax.crypto.SecretKey

class SecretKeySpec(private val key: ByteArray, override val algorithm: String) : SecretKey {
    override val encoded: ByteArray get() = key.copyOf()
}

class GCMParameterSpec(val tLen: Int, val iv: ByteArray)
class IvParameterSpec(val iv: ByteArray)
