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
}
