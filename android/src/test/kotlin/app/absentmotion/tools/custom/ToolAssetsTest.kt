package app.absentmotion.tools.custom

import app.absentmotion.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class ToolAssetsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val signer = TestSigner()

    private fun wav(bytes: Int): ByteArray {
        val body = Random(bytes).nextBytes(bytes)
        "RIFF".toByteArray().copyInto(body, 0)
        "WAVE".toByteArray().copyInto(body, 8)
        return body
    }

    private fun mp3(bytes: Int): ByteArray = Random(bytes + 1).nextBytes(bytes).also { "ID3".toByteArray().copyInto(it, 0) }

    private fun refused(id: Int, block: () -> Unit) {
        try {
            block()
            fail("expected a refusal")
        } catch (e: ToolProblem) {
            assertEquals(id, e.text.id)
        }
    }

    private fun small() = toolFiles() + ("small.wav" to wav(500_000))

    private fun packFile(files: Map<String, ByteArray>): File = tmp.newFile().apply { writeBytes(zipOf(files)) }

    @Test fun aSoundPackKeepsItsSoundsOnDiskAndInstallsThem() {
        val files = toolFiles() + mapOf("boom.wav" to wav(300_000), "Hit 2.mp3" to mp3(200_000))
        val store = ToolStore(tmp.newFolder("tools"), 999, signer.keys)
        val review = store.review(packFile(signer.sign(files)), "file")
        assertTrue(review.signed)
        assertEquals(setOf("boom.wav", "Hit 2.mp3"), review.assets.keys)
        assertTrue(review.assets.values.all { it.file?.isFile == true })
        assertFalse(review.files.keys.any { it.endsWith(".wav") || it.endsWith(".mp3") })
        val tool = store.install(review)
        assertEquals(listOf("Hit 2.mp3", "boom.wav"), tool.assets)
        assertArrayEquals(files.getValue("boom.wav"), tool.asset("boom.wav")!!.readBytes())
        assertEquals(null, tool.asset("main.js"))
        assertTrue(store.list().single().signed)
        File(tool.files, "boom.wav").appendBytes(byteArrayOf(1))
        assertTrue(store.list().isEmpty())
    }

    @Test fun unsignedToolsAddedFromAFileMayBeAsBigAsSignedOnes() {
        val files = toolFiles() + ("big.wav" to wav(6 shl 20))
        val store = ToolStore(tmp.newFolder("tools"), 999, signer.keys)
        assertEquals(6L shl 20, store.review(packFile(signer.sign(files)), "file").assets.getValue("big.wav").size)
        refused(R.string.ctool_too_big) { readPackage(zipOf(signer.sign(files)), 999, emptyList(), keys = signer.keys) }
        refused(R.string.ctool_not_signed) { readPackage(packFile(files), tmp.newFolder(), 999, emptyList(), keys = signer.keys) }
        refused(R.string.ctool_not_signed) { readPackage(packFile(small()), tmp.newFolder(), 999, emptyList(), keys = signer.keys) }
        assertEquals(6L shl 20, readPackage(packFile(files), tmp.newFolder(), 999, emptyList(), keys = signer.keys, verify = false).assets.getValue("big.wav").size)
        val small = small()
        assertEquals(setOf("small.wav"), readPackage(packFile(small), tmp.newFolder(), 999, emptyList(), keys = signer.keys, verify = false).assets.keys)
        assertEquals(setOf("small.wav"), readPackage(zipOf(small), 999, emptyList(), keys = signer.keys, verify = false).assets.keys)
    }

    @Test fun soundsMustLookLikeSoundsAndBombsAreRefused() {
        val store = ToolStore(tmp.newFolder("tools"), 999, signer.keys)
        refused(R.string.ctool_bad_audio) { store.review(packFile(signer.sign(toolFiles() + ("fake.mp3" to Random(3).nextBytes(4000)))), "file") }
        refused(R.string.ctool_bad_audio) { store.review(packFile(signer.sign(toolFiles() + ("fake.ogg" to wav(4000)))), "file") }
        refused(R.string.ctool_extra_file) { store.review(packFile(signer.sign(toolFiles() + ("song.aac" to mp3(4000)))), "file") }
        val bomb = ByteArray(20 shl 20).also { "RIFF".toByteArray().copyInto(it, 0); "WAVE".toByteArray().copyInto(it, 8) }
        refused(R.string.ctool_bad_zip) { store.review(packFile(signer.sign(toolFiles() + ("bomb.wav" to bomb))), "file") }
        refused(R.string.ctool_too_big) { store.review(packFile(signer.sign(toolFiles() + ("big.wasm" to ByteArray(MAX_SIGNED_WASM_BYTES + 1)))), "file") }
        assertTrue(File(tmp.root, "tools").listFiles()!!.none { it.name.startsWith(".incoming-") })
    }

    @Test fun headersOfEveryAllowedSoundAreKnown() {
        assertTrue(audioHeaderOk("a.mp3", "ID3....".toByteArray()))
        assertTrue(audioHeaderOk("a.mp3", byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0, 0)))
        assertTrue(audioHeaderOk("a.wav", wav(64)))
        assertTrue(audioHeaderOk("a.ogg", "OggS....".toByteArray()))
        assertTrue(audioHeaderOk("a.opus", "OggS....".toByteArray()))
        assertTrue(audioHeaderOk("a.m4a", "\u0000\u0000\u0000\u0020ftypM4A ".toByteArray()))
        assertTrue(audioHeaderOk("a.flac", "fLaC....".toByteArray()))
        assertFalse(audioHeaderOk("a.flac", "OggS....".toByteArray()))
        assertFalse(audioHeaderOk("a.wav", "RIFF....AVI ".toByteArray()))
    }

    @Test fun theWindowOptionIsAPageOrAPanel() {
        assertFalse(parseManifest(manifestJson(), 999).panel)
        assertTrue(parseManifest(manifestJson(extra = ", \"window\": \"panel\""), 999).panel)
        refused(R.string.ctool_missing_field) { parseManifest(manifestJson(extra = ", \"window\": \"floating\""), 999) }
        refused(R.string.ctool_missing_field) { parseManifest(manifestJson(extra = ", \"window\": 2"), 999) }
    }

    @Test fun signedToolsGetMoreWebAssemblyMemoryOnlyOnBigPhones() {
        val base = JsLimits()
        assertEquals(base.wasmMemory, base.forTool(signed = false, ramBytes = 12L shl 30).wasmMemory)
        assertEquals(128L shl 20, signedWasmMemory(2L shl 30))
        assertEquals(256L shl 20, signedWasmMemory(4L shl 30))
        assertEquals(512L shl 20, signedWasmMemory(8L shl 30))
    }

    @Test fun framesTurnTheRightWay() {
        val pixels = intArrayOf(1, 2, 3, 4, 5, 6)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), turnedPixels(pixels, 3, 2, 90).first)
        assertEquals(2 to 3, turnedPixels(pixels, 3, 2, 90).let { it.second to it.third })
        assertArrayEquals(intArrayOf(6, 5, 4, 3, 2, 1), turnedPixels(pixels, 3, 2, 180).first)
        assertArrayEquals(intArrayOf(3, 6, 2, 5, 1, 4), turnedPixels(pixels, 3, 2, 270).first)
        assertArrayEquals(pixels, turnedPixels(pixels, 3, 2, 0).first)
    }
}
