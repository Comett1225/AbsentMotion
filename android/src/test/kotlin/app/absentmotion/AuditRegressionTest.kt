package app.absentmotion

import androidx.compose.ui.geometry.Offset
import app.absentmotion.audio.PcmChunk
import app.absentmotion.audio.PcmSource
import app.absentmotion.audio.Waveforms
import app.absentmotion.editor.previewDirtyRanges
import app.absentmotion.editor.withSplitParts
import app.absentmotion.effects.AddedEffectMaxBytes
import app.absentmotion.effects.AddedEffectStore
import app.absentmotion.effects.readBundledAddedEffect
import app.absentmotion.fonts.streamZipFonts
import app.absentmotion.fonts.unicodeGlyph
import app.absentmotion.media.Yuv
import app.absentmotion.media.luma
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.ui.editor.previewFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.file.Files

class AuditRegressionTest {
    @Test fun previewDirtyRangesHandlesNegativeLastFrame() {
        val a = XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "0", "fillType" to "color"), listOf(XmlNode("fillColor", linkedMapOf("value" to "#ffff0000"))))
        val b = XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "0", "fillType" to "color"), listOf(XmlNode("fillColor", linkedMapOf("value" to "#ff00ff00"))))
        val before = Scene(XmlNode("scene", linkedMapOf("width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to "-1"), listOf(a)))
        val after = Scene(XmlNode("scene", linkedMapOf("width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to "-1"), listOf(b)))
        assertEquals(emptyList<IntRange>(), previewDirtyRanges(before, after))
    }

    @Test fun yuvLumaClampsHorizontalIndexWhenWidthSmallerThanFactor() {
        val bytes = ByteArray(2 * 6) { 120.toByte() }
        val buf = ByteBuffer.wrap(bytes)
        val luma = Yuv(buf, 2, 1, buf, buf, 2, 1, 0, 0, 2, 6).luma(3)
        assertEquals(1, luma.width)
        assertEquals(2, luma.height)
        assertEquals(120, luma.pixels[0].toInt() and 0xFF)
        assertEquals(120, luma.pixels[1].toInt() and 0xFF)
    }

    @Test fun previewFrameReturnsPositiveScaleWhenHeightOrSceneIsZero() {
        val (s1, dx1, dy1) = previewFrame(1080f, 0f, 0f, 1080f, 1920f, 1f, Offset.Zero)
        assertTrue(s1 > 0f && s1.isFinite() && dx1.isFinite() && dy1.isFinite())
        val (s2, dx2, dy2) = previewFrame(1080f, 1920f, 0f, 0f, 1920f, 1f, Offset.Zero)
        assertTrue(s2 > 0f && s2.isFinite() && dx2.isFinite() && dy2.isFinite())
    }

    @Test fun addedEffectStoreReloadsEffectsBetween512KbAnd528Kb() {
        val dir = Files.createTempDirectory("am-fx-store").toFile()
        try {
            val store = AddedEffectStore(dir)
            val pad = "a".repeat(AddedEffectMaxBytes + 4096)
            val raw = """{"id":"big","name":"Big","author":"Demo","category":"color","params":[],"sksl":"half4 main(float2 p){return image.eval(p);}","description":"$pad"}"""
            val parsed = readBundledAddedEffect("effects/demo.big.json", raw.toByteArray()).second.getOrThrow()
            store.put(parsed, null)
            assertEquals(listOf("demo.big"), store.definitions().map { it.key })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun splitPartsClearsLockAttributeFromSourceLayer() {
        val locked = Layer(XmlNode("shape", linkedMapOf("id" to "1", "label" to "Src", "startTime" to "0", "endTime" to "1000", "lock" to "all", "fillType" to "color")))
        val scene = Scene(XmlNode("scene", linkedMapOf("width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to "1000"), listOf(locked.node)))
        val media = MediaDeclaration(XmlNode("media", linkedMapOf("uri" to "file:///tmp/part.png", "type" to "image", "width" to "100", "height" to "100")))
        val next = scene.withSplitParts(locked, listOf("Part 1" to media), 99L, "Split", 0, 1, 0)
        assertFalse(next.layer(99L)!!.nested!!.layers.single().locked)
    }

    @Test fun waveformPeaksOfClampsHugeDuration() {
        for (duration in listOf(30_000_000_000_000L, Long.MAX_VALUE)) {
            val peaks = Waveforms.peaksOf(object : PcmSource {
                override val durationUs: Long = duration
                override fun seek(us: Long) {}
                override fun next(): PcmChunk? = null
                override fun close() {}
            })
            assertEquals(1, peaks.data.size)
        }
    }

    @Test fun layerWithValueInsertsMissingPropertyChild() {
        val layer = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "1000", "s" to ".rect")))
        val edited = layer.withValue(PropRef.shape("size"), "200,200")
        val prop = edited.element(PropRef.shape("size"))
        assertEquals("property", prop?.name)
        assertEquals("size", prop?.get("name"))
        assertEquals("200,200", prop?.get("value"))
    }

    @Test fun fontFileUnicodeGlyphRejectsHighBitCmapOffsets() {
        val cmap = byteArrayOf(0, 0, 0, 1, 0, 0, 0, 3, 0x80.toByte(), 0, 0, 0x10)
        assertEquals(0, unicodeGlyph(cmap, 65))
    }

    @Test fun streamZipFontsDeliversEachEntryOnceAcrossCharsetFallback() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out, Charsets.ISO_8859_1).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("first.ttf"))
            zip.write(byteArrayOf(0, 1, 0, 0))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("caf\u00e9.ttf"))
            zip.write(byteArrayOf(0, 1, 0, 0))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("last.ttf"))
            zip.write(byteArrayOf(0, 1, 0, 0))
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        val seen = mutableListOf<String>()
        streamZipFonts({ java.io.ByteArrayInputStream(bytes) }) { name, _ -> seen += name }
        assertEquals(listOf("first.ttf", "caf\u00e9.ttf", "last.ttf"), seen)
    }
}
