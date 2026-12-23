package app.absentmotion.tools.custom

import app.absentmotion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.Signature
import kotlin.random.Random

class ToolTrustTest {
    private val signer = TestSigner()
    private val keys = listOf(signer.key)

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }


    @Test fun ed25519MatchesTheStandardAndTheJdk() {
        val public = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519.verify(public, ByteArray(0), sig))
        assertFalse(Ed25519.verify(public, byteArrayOf(0), sig))
        val raw = java.util.Base64.getDecoder().decode(signer.key.spki).copyOfRange(12, 44)
        repeat(20) {
            val message = Random(it).nextBytes(it * 37)
            val s = Signature.getInstance("Ed25519").run { initSign(signer.private); update(message); sign() }
            assertTrue(Ed25519.verify(raw, message, s))
            val broken = s.copyOf().also { b -> b[it % 64] = (b[it % 64].toInt() xor 1).toByte() }
            assertFalse(Ed25519.verify(raw, message, broken))
        }
        val big = sig.copyOf().also { for (i in 32 until 64) it[i] = 0xFF.toByte() }
        assertFalse(Ed25519.verify(public, ByteArray(0), big))
    }

    private fun notSigned(block: () -> Unit) {
        try { block(); fail("expected: not signed by AbsentMotion") } catch (e: ToolProblem) { assertEquals(R.string.ctool_not_signed, e.text.id) }
    }

    private fun ownerSigned(name: String) = unzipTool(java.io.File("../testdata/tools/signed/$name.amtool").readBytes())

    @Test fun theOwnersPackagesVerifyWithTheKeyInTheApp() {
        for (name in ExampleTools) {
            val files = ownerSigned(name)
            assertTrue(name, signed(files))
            val review = reviewOf(files, Int.MAX_VALUE, emptyList(), verify = true)
            assertEquals(name, review.manifest.id)
            assertTrue(review.signed)
            assertFalse(name, signed(files, keys))
        }
    }

    @Test fun everyChangedByteBreaksTheOwnersSignature() {
        for (name in ExampleTools) {
            val files = ownerSigned(name)
            for ((file, bytes) in files) {
                if (file == SIGNATURE_FILE) continue
                for (at in listOf(0, bytes.size / 2, bytes.size - 1)) {
                    val changed = bytes.copyOf().also { it[at] = (it[at].toInt() xor 0x20).toByte() }
                    assertFalse("$name $file $at", signed(files + (file to changed)))
                }
                assertFalse("$name $file longer", signed(files + (file to bytes + 0x20)))
                if (file != "tool.json" && file != "main.js" && file != "logo.svg") assertFalse("$name without $file", signed(files - file))
            }
            assertFalse(signed(files + ("LICENSE" to "MIT".toByteArray())))
            assertFalse(signed(files + ("extra.wasm" to byteArrayOf(0, 97, 115, 109))))
        }
    }

    @Test fun signaturesCannotBeMovedRelabelledOrForged() {
        val a = ownerSigned("haptics-demo")
        val b = ownerSigned("build-timer")
        assertFalse(signed(a + (SIGNATURE_FILE to b.getValue(SIGNATURE_FILE))))
        val text = a.getValue(SIGNATURE_FILE).decodeToString()
        assertFalse(signed(a + (SIGNATURE_FILE to text.replace("tools-2026-12", "test-2026-12").toByteArray())))
        assertFalse(signed(a + (SIGNATURE_FILE to text.replace("}", ", \"badge\": \"official\"}").toByteArray())))
        assertFalse(signed(a + (SIGNATURE_FILE to "{\"key\": \"tools-2026-12\"}".toByteArray())))
        assertFalse(signed(a + (SIGNATURE_FILE to "not json".toByteArray())))
        val stranger = TestSigner()
        val forged = stranger.sign(a, keyId = "tools-2026-12")
        assertFalse(signed(forged))
        notSigned { reviewOf(forged, Int.MAX_VALUE, emptyList(), verify = true) }
        notSigned { reviewOf(a - SIGNATURE_FILE, Int.MAX_VALUE, emptyList(), verify = true) }
        notSigned { reviewOf(stranger.sign(toolFiles(), keyId = "unit"), 64, emptyList(), verify = true) }
    }

    @Test fun aTestKeyOnlyCountsWhereItIsGiven() {
        val files = signer.sign(toolFiles())
        assertTrue(signed(files, keys))
        assertFalse(signed(files))
        notSigned { reviewOf(files, 64, emptyList(), verify = true) }
        assertEquals("demo", reviewOf(files, 64, emptyList(), keys = keys, verify = true).manifest.id)
    }

    @Test fun verificationOffSkipsOnlyTheSignature() {
        val review = reviewOf(toolFiles(), 64, emptyList(), verify = false)
        assertFalse(review.signed)
        try { reviewOf(toolFiles(manifest = "not json"), 64, emptyList(), verify = false); fail() } catch (e: ToolProblem) { assertEquals(R.string.ctool_bad_manifest, e.text.id) }
        try { reviewOf(toolFiles() + ("evil.so" to ByteArray(4)), 64, emptyList(), verify = false); fail() } catch (e: ToolProblem) { assertEquals(R.string.ctool_extra_file, e.text.id) }
    }

    @Test fun normalBuildsHaveVerificationOn() {
        assertFalse(app.absentmotion.BuildConfig.TOOL_VERIFY_OFF)
        assertFalse(ToolVerification.off)
    }
}
