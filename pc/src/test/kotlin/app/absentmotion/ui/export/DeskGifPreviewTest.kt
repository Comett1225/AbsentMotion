package app.absentmotion.ui.export

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskBack
import app.absentmotion.desk.DeskKeys
import app.absentmotion.export.ExportKind
import app.absentmotion.export.GifWriter
import app.absentmotion.ui.home.DeskModals
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class DeskGifPreviewTest {
    @get:Rule val temp = TemporaryFolder()

    private class SubFrame(val x: Int, val y: Int, val w: Int, val h: Int, val colorIndex: Int, val delayCs: Int, val disposal: Int, val transparent: Boolean = false)

    private fun solidRgba(width: Int, height: Int, r: Int, g: Int, b: Int, a: Int = 255): ByteArray {
        val out = ByteArray(width * height * 4)
        var i = 0
        while (i < out.size) {
            out[i] = r.toByte()
            out[i + 1] = g.toByte()
            out[i + 2] = b.toByte()
            out[i + 3] = a.toByte()
            i += 4
        }
        return out
    }

    private fun writeEncoderGif(file: File, width: Int, height: Int, frames: List<Pair<Triple<Int, Int, Int>, Long>>): File {
        file.outputStream().buffered().use { out ->
            val writer = GifWriter(out, width, height)
            var endMs = 0L
            for ((rgb, ms) in frames) {
                endMs += ms
                writer.frame(solidRgba(width, height, rgb.first, rgb.second, rgb.third), endMs)
            }
            writer.finish()
        }
        return file
    }

    private fun writeDisposalGif(file: File, width: Int, height: Int, frames: List<SubFrame>): File {
        val palette = intArrayOf(
            0x000000,
            0xFF0000,
            0x00FF00,
            0x0000FF,
            0xFFFF00,
            0x00FFFF,
            0xFF00FF,
            0xFFFFFF,
        )
        val out = ByteArrayOutputStream()
        fun short(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        out.write("GIF89a".toByteArray(Charsets.ISO_8859_1))
        short(width)
        short(height)
        out.write(0xF2)
        out.write(0)
        out.write(0)
        for (c in palette) {
            out.write((c shr 16) and 255)
            out.write((c shr 8) and 255)
            out.write(c and 255)
        }
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 1, 0, 0, 0))
        for (f in frames) {
            val packed = ((f.disposal and 7) shl 2) or (if (f.transparent) 1 else 0)
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, packed.toByte()))
            short(f.delayCs)
            out.write(0)
            out.write(0)
            out.write(0x2C)
            short(f.x)
            short(f.y)
            short(f.w)
            short(f.h)
            out.write(0)
            writeFixedNineBitLzw(out, ByteArray(f.w * f.h) { f.colorIndex.toByte() })
        }
        out.write(0x3B)
        file.writeBytes(out.toByteArray())
        return file
    }

    private fun writeFixedNineBitLzw(out: ByteArrayOutputStream, indices: ByteArray) {
        out.write(8)
        val block = ByteArray(255)
        var blockLen = 0
        var acc = 0
        var accBits = 0
        fun flush() {
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(block, 0, blockLen)
                blockLen = 0
            }
        }
        fun put(code: Int) {
            acc = acc or (code shl accBits)
            accBits += 9
            while (accBits >= 8) {
                block[blockLen++] = (acc and 255).toByte()
                if (blockLen == 255) flush()
                acc = acc ushr 8
                accBits -= 8
            }
        }
        put(256)
        var run = 0
        for (b in indices) {
            put(b.toInt() and 255)
            run++
            if (run == 200) {
                put(256)
                run = 0
            }
        }
        put(257)
        if (accBits > 0) {
            block[blockLen++] = (acc and 255).toByte()
            if (blockLen == 255) flush()
        }
        flush()
        out.write(0)
    }

    private fun closeColor(expected: Int, actual: Int, tol: Int = 8): Boolean {
        val ea = (expected ushr 24) and 255
        val aa = (actual ushr 24) and 255
        if (kotlin.math.abs(ea - aa) > tol) return false
        if (ea == 0 && aa == 0) return true
        for (shift in intArrayOf(16, 8, 0)) {
            if (kotlin.math.abs(((expected shr shift) and 255) - ((actual shr shift) and 255)) > tol) return false
        }
        return true
    }

    @Test fun streamsExportedGifWithExactDurationsAndBoundedBitmaps() {
        val spec = listOf(
            Triple(220, 40, 40) to 40L,
            Triple(40, 200, 60) to 80L,
            Triple(40, 80, 220) to 120L,
            Triple(230, 210, 30) to 60L,
            Triple(200, 50, 200) to 100L,
        )
        val file = writeEncoderGif(temp.newFile("exported.gif"), 24, 16, spec)
        val seenDurations = ArrayList<Int>()
        val seenColors = ArrayList<Int>()
        val identities = HashSet<Int>()
        streamGifFrames(file, 720, loop = false) { image, duration ->
            val bmp = image.asSkiaBitmap()
            identities += System.identityHashCode(bmp)
            seenDurations += duration
            seenColors += bmp.getColor(bmp.width / 2, bmp.height / 2)
            assertEquals(24, image.width)
            assertEquals(16, image.height)
            true
        }
        assertEquals(listOf(40, 80, 120, 60, 100), seenDurations)
        assertEquals(3, identities.size)
        spec.forEachIndexed { i, (rgb, _) ->
            val expected = (0xFF shl 24) or (rgb.first shl 16) or (rgb.second shl 8) or rgb.third
            assertTrue("frame $i expected ${expected.toUInt().toString(16)} got ${seenColors[i].toUInt().toString(16)}", closeColor(expected, seenColors[i]))
        }
    }

    @Test fun scalesLargeFramesDownToPreviewSide() {
        val file = writeEncoderGif(
            temp.newFile("large.gif"),
            1000,
            500,
            listOf(Triple(255, 0, 0) to 50L, Triple(0, 0, 255) to 50L),
        )
        val sizes = ArrayList<Pair<Int, Int>>()
        streamGifFrames(file, 400, loop = false) { image, _ ->
            sizes += image.width to image.height
            true
        }
        assertEquals(listOf(400 to 200, 400 to 200), sizes)
    }

    @Test fun honoursKeepRestorePreviousAndRestoreBackgroundDisposal() {
        val file = writeDisposalGif(
            temp.newFile("disposal.gif"),
            16,
            16,
            listOf(
                SubFrame(0, 0, 16, 16, 1, 5, 1),
                SubFrame(0, 0, 8, 8, 2, 7, 1),
                SubFrame(8, 0, 8, 8, 3, 9, 3),
                SubFrame(0, 8, 8, 8, 6, 8, 3),
                SubFrame(0, 8, 8, 8, 4, 11, 2),
                SubFrame(8, 8, 8, 8, 5, 6, 1),
                SubFrame(12, 0, 4, 4, 7, 10, 1),
            ),
        )
        val bytes = file.readBytes()
        val expectedFrames = Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { codec ->
                val info = codec.imageInfo.withColorAlphaType(ColorAlphaType.PREMUL)
                val frames = codec.framesInfo
                List(frames.size) { i ->
                    val single = Bitmap().apply { allocPixels(info); erase(0) }
                    try {
                        codec.readPixels(single, i)
                        val pixels = IntArray(16 * 16) { idx -> single.getColor(idx % 16, idx / 16) }
                        pixels to frames[i].duration
                    } finally {
                        single.close()
                    }
                }
            }
        }
        val durations = ArrayList<Int>()
        val identities = HashSet<Int>()
        var count = 0
        val samples = ArrayList<IntArray>()
        streamGifFrames(file, 16, loop = false) { image, duration ->
            val bmp = image.asSkiaBitmap()
            identities += System.identityHashCode(bmp)
            durations += duration
            val (expectedPixels, expectedDuration) = expectedFrames[count]
            assertEquals("duration frame $count", expectedDuration, duration)
            for (y in 0 until 16) for (x in 0 until 16) {
                assertEquals("frame $count ($x,$y)", expectedPixels[y * 16 + x], bmp.getColor(x, y))
            }
            samples += intArrayOf(bmp.getColor(2, 2), bmp.getColor(10, 2), bmp.getColor(2, 10), bmp.getColor(10, 10), bmp.getColor(14, 2))
            count++
            true
        }
        assertEquals(expectedFrames.size, count)
        assertEquals(listOf(50, 70, 90, 80, 110, 60, 100), durations)
        assertEquals(3, identities.size)
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val yellow = 0xFFFFFF00.toInt()
        val cyan = 0xFF00FFFF.toInt()
        val magenta = 0xFFFF00FF.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(red, samples[0][0])
        assertEquals(green, samples[1][0])
        assertEquals(blue, samples[2][1])
        assertEquals(red, samples[3][1])
        assertEquals(magenta, samples[3][2])
        assertEquals(yellow, samples[4][2])
        assertEquals(red, samples[4][1])
        assertEquals(0x00000000, samples[5][2])
        assertEquals(cyan, samples[5][3])
        assertEquals(green, samples[6][0])
        assertEquals(white, samples[6][4])
        assertEquals(0x00000000, samples[6][2])
    }

    @Test fun singleFrameAndInvalidFilesStopCleanly() {
        val single = writeEncoderGif(temp.newFile("single.gif"), 16, 16, listOf(Triple(10, 200, 30) to 50L))
        var seen = 0
        streamGifFrames(single, 720, loop = true) { _, _ -> seen++; true }
        assertEquals(1, seen)
        var missing = 0
        streamGifFrames(File(temp.root, "missing.gif"), 720, loop = true) { _, _ -> missing++; true }
        assertEquals(0, missing)
        val corrupt = temp.newFile("bad.gif").apply { writeBytes("not a gif".toByteArray()) }
        var bad = 0
        streamGifFrames(corrupt, 720, loop = true) { _, _ -> bad++; true }
        assertEquals(0, bad)
    }

    @Test fun previewAndViewerAnimateGifAndStopWhenInactive() {
        val file = writeEncoderGif(
            temp.newFile("ui.gif"),
            96,
            64,
            listOf(
                Triple(230, 30, 30) to 70L,
                Triple(30, 210, 50) to 70L,
                Triple(30, 70, 230) to 70L,
            ),
        )
        var active by mutableStateOf(true)
        runSkikoComposeUiTest(size = Size(800f, 600f)) {
            setContent {
                Box(Modifier.fillMaxSize().background(Color.Black).testTag("stage")) {
                    if (active) DeskExportPreview(ExportKind.Gif, listOf(Uri.fromFile(file)))
                }
            }
            fun centerColor(): Int = onNodeWithTag("stage").captureToImage().toAwtImage().let { it.getRGB(it.width / 2, it.height / 2) }
            val smallColors = HashSet<Int>()
            waitUntil(timeoutMillis = 5_000) {
                val c = centerColor()
                if (c != java.awt.Color.BLACK.rgb) smallColors += c
                smallColors.size >= 2
            }
            onAllNodes(isRoot()).onFirst().performMouseInput { click(Offset(400f, 300f)) }
            mainClock.advanceTimeBy(300)
            onNodeWithContentDescription("Close").assertExists()
            runOnIdle { assertEquals(1, DeskModals.open) }
            val viewerColors = HashSet<Int>()
            waitUntil(timeoutMillis = 5_000) {
                val c = centerColor()
                if (c != java.awt.Color.BLACK.rgb) viewerColors += c
                viewerColors.size >= 2
            }
            runOnIdle { assertFalse(DeskKeys.viewer!!.invoke(KeyEvent(Key.Spacebar, KeyEventType.KeyDown))) }
            runOnIdle { assertTrue(DeskBack.back()) }
            mainClock.advanceTimeBy(300)
            onAllNodesWithContentDescription("Close").assertCountEquals(0)
            runOnIdle { assertEquals(0, DeskModals.open) }
            runOnIdle { active = false }
            mainClock.advanceTimeBy(200)
        }
    }
}
