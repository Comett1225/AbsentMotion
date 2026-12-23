package app.absentmotion.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.absentmotion.effects.EffectCatalog
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class EffectPictureTest {
    @Test fun reusingATileShowsTheNewEffectPicture() {
        val recent = "test/recent.png"
        val favourite = "test/favourite.png"
        val missing = "test/missing.png"
        val images = mapOf(recent to png(java.awt.Color.RED), favourite to png(java.awt.Color.GREEN))
        val catalog = EffectCatalog(open = { images.getValue(it).inputStream() })
        val path = mutableStateOf(recent)
        runSkikoComposeUiTest(size = Size(64f, 64f)) {
            setContent {
                Box(Modifier.size(40.dp).background(Color.Blue).testTag("thumbnail")) {
                    EffectPicture(catalog, path.value, ContentScale.FillBounds)
                }
            }
            val tile = onNodeWithTag("thumbnail")
            fun centerColor(): Int = tile.captureToImage().toAwtImage().let { it.getRGB(it.width / 2, it.height / 2) }
            waitUntil(timeoutMillis = 5_000) { centerColor() == java.awt.Color.RED.rgb }
            runOnIdle { path.value = favourite }
            waitUntil(timeoutMillis = 5_000) { centerColor() == java.awt.Color.GREEN.rgb }
            runOnIdle { path.value = missing }
            waitUntil(timeoutMillis = 5_000) { centerColor() == java.awt.Color.BLUE.rgb }
            runOnIdle { path.value = recent }
            waitUntil(timeoutMillis = 5_000) { centerColor() == java.awt.Color.RED.rgb }
        }
    }

    private fun png(color: java.awt.Color): ByteArray {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, color.rgb)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test fun animatedThumbnailsDecodeEachFrameOnceAndMatchDecodingEveryFrameAlone() {
        val thumbs = java.io.File("../shared/assets/effects/thumb")
        val all = thumbs.listFiles().orEmpty().filter { it.extension == "webp" }.sortedBy { it.name }
        assertEquals("every effect picture decodes", emptyList<String>(), all.filter { decodeFrames(it.readBytes()) == null }.map { it.name })
        val files = listOf(thumbs.resolve("autoshake.webp"), thumbs.resolve("beatblur.webp")) + all.take(40)
        var ordered = 0L
        var alone = 0L
        var animated = 0
        for (file in files.distinct()) {
            val bytes = file.readBytes()
            val started = System.nanoTime()
            val (frames, durations) = decodeFrames(bytes) ?: error("${file.name} did not decode")
            ordered += System.nanoTime() - started
            org.junit.Assert.assertEquals(frames.size, durations.size)
            val codec = org.jetbrains.skia.Codec.makeFromData(org.jetbrains.skia.Data.makeFromBytes(bytes))
            if (codec.frameCount > 1) animated++
            val began = System.nanoTime()
            val info = codec.imageInfo.withColorAlphaType(org.jetbrains.skia.ColorAlphaType.PREMUL)
            frames.forEachIndexed { i, frame ->
                val single = org.jetbrains.skia.Bitmap().apply { allocPixels(info); erase(0) }
                codec.readPixels(single, i)
                org.junit.Assert.assertArrayEquals("${file.name} frame $i", single.readPixels(info, info.minRowBytes, 0, 0), frame.readPixels(info, info.minRowBytes, 0, 0))
            }
            alone += System.nanoTime() - began
        }
        org.junit.Assert.assertTrue("no animated thumbnails were checked", animated > 0)
        println("thumbnails: ${files.size} files, $animated animated, in order ${ordered / 1_000_000} ms, every frame alone ${alone / 1_000_000} ms")
    }
}
