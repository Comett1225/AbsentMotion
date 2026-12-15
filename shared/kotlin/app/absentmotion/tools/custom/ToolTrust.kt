package app.absentmotion.tools.custom

import app.absentmotion.BuildConfig
import app.absentmotion.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64

internal class TrustKey(val id: String, val spki: String)

internal val ToolKeys = listOf(TrustKey("tools-2026-12", "MCowBQYDK2VwAyEASw7UWbXUrSPk9uK6fL2A/O+ENZLjbQ+ZRlFf0jXPOz8="))

object ToolVerification {
    var unsignedAllowed by mutableStateOf(false)
    val off: Boolean get() = BuildConfig.TOOL_VERIFY_OFF || unsignedAllowed
}

internal fun signedMessage(files: Map<String, ByteArray>, assets: Map<String, ToolBlob> = emptyMap()): ByteArray = canonicalListing(files, assets).toByteArray(Charsets.UTF_8)

internal fun signed(files: Map<String, ByteArray>, keys: List<TrustKey> = ToolKeys, assets: Map<String, ToolBlob> = emptyMap()): Boolean {
    val raw = files[SIGNATURE_FILE] ?: return false
    val json = runCatching { JSONObject(raw.decodeToString()) }.getOrNull() ?: return false
    if (json.length() != 2) return false
    val key = keys.firstOrNull { it.id == json.optString("key") } ?: return false
    val signature = runCatching { Base64.getDecoder().decode(json.optString("signature")) }.getOrNull() ?: return false
    val public = runCatching { Base64.getDecoder().decode(key.spki) }.getOrNull()?.takeIf { it.size == 44 }?.copyOfRange(12, 44) ?: return false
    return Ed25519.verify(public, signedMessage(files, assets), signature)
}

internal fun requireSigned(files: Map<String, ByteArray>, keys: List<TrustKey> = ToolKeys, verify: Boolean = !ToolVerification.off, assets: Map<String, ToolBlob> = emptyMap()) {
    if (verify && !signed(files, keys, assets)) problem(R.string.ctool_not_signed)
}

internal object Ed25519 {
    private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    private val Q = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
    private val D = BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P) % P
    private val SqrtM1 = BigInteger.valueOf(2).modPow((P - BigInteger.ONE).shiftRight(2), P)
    private val G: Array<BigInteger> = run {
        val y = BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P
        val x = recoverX(y, 0)!!
        arrayOf(x, y, BigInteger.ONE, x * y % P)
    }

    private fun add(a: Array<BigInteger>, b: Array<BigInteger>): Array<BigInteger> {
        val e1 = (a[1] - a[0]) * (b[1] - b[0]) % P
        val e2 = (a[1] + a[0]) * (b[1] + b[0]) % P
        val c = BigInteger.valueOf(2) * a[3] * b[3] % P * D % P
        val d = BigInteger.valueOf(2) * a[2] * b[2] % P
        val e = e2 - e1
        val f = d - c
        val g = d + c
        val h = e2 + e1
        return arrayOf(e * f % P, g * h % P, f * g % P, e * h % P)
    }

    private fun mul(s: BigInteger, point: Array<BigInteger>): Array<BigInteger> {
        var q = arrayOf(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        var p = point
        for (i in 0 until s.bitLength()) {
            if (s.testBit(i)) q = add(q, p)
            p = add(p, p)
        }
        return q
    }

    private fun same(a: Array<BigInteger>, b: Array<BigInteger>) =
        (a[0] * b[2] - b[0] * a[2]).mod(P).signum() == 0 && (a[1] * b[2] - b[1] * a[2]).mod(P).signum() == 0

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val x2 = (y * y - BigInteger.ONE) * (D * y * y + BigInteger.ONE).modInverse(P) % P
        if (x2.mod(P).signum() == 0) return if (sign == 1) null else BigInteger.ZERO
        var x = x2.mod(P).modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
        if ((x * x - x2).mod(P).signum() != 0) x = x * SqrtM1 % P
        if ((x * x - x2).mod(P).signum() != 0) return null
        if (x.testBit(0) != (sign == 1)) x = P - x
        return x
    }

    private fun little(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())

    private fun decode(bytes: ByteArray): Array<BigInteger>? {
        if (bytes.size != 32) return null
        val raw = little(bytes)
        val y = raw.clearBit(255)
        val x = recoverX(y, if (raw.testBit(255)) 1 else 0) ?: return null
        return arrayOf(x, y, BigInteger.ONE, x * y % P)
    }

    fun verify(public: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (public.size != 32 || signature.size != 64) return false
        val a = decode(public) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val r = decode(rBytes) ?: return false
        val s = little(signature.copyOfRange(32, 64))
        if (s >= Q) return false
        val digest = MessageDigest.getInstance("SHA-512").run { update(rBytes); update(public); update(message); digest() }
        val h = little(digest).mod(Q)
        return same(mul(s, G), add(r, mul(h, a)))
    }
}
