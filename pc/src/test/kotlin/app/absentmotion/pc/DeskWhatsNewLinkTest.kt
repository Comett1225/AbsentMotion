package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.home.ReportLinks
import app.absentmotion.ui.home.WhatsNew
import app.absentmotion.ui.home.WhatsNewCard
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class DeskWhatsNewLinkTest {
    private val repo = File("..").canonicalFile

    @Test fun theCreditLinkInWhatsNewOpensTheDiscordServer() {
        val notes = WhatsNew.parse(repo.resolve("shared/assets/whats-new/5.4.6.md").readText())
        val opened = mutableListOf<String>()
        val handler = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        for ((name, size) in listOf("phone" to Size(400f, 800f), "computer" to Size(1280f, 800f))) runSkikoComposeUiTest(size = size) {
            opened.clear()
            setContent {
                CompositionLocalProvider(LocalUriHandler provides handler) {
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A3A40)).padding(horizontal = 16.dp, vertical = 24.dp), Alignment.Center) {
                        WhatsNewCard(notes, "Continue", ReportLinks.BuiltIn::named, {})
                    }
                }
            }
            waitForIdle()
            val dir = File("build/ui-shots/whatsnew").also { it.mkdirs() }
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("5.4.6-$name.png"))
            onAllNodesWithText("discord.gg/devizon", substring = true).onFirst().performFirstLinkClick()
            waitForIdle()
            assertEquals(listOf("https://discord.gg/devizon"), opened)
        }
    }
}
