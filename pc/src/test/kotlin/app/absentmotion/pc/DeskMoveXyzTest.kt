package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.model.Scene
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskMoveXyzTest {
    @Test fun xyzRotationRowsFitTheMovePad() {
        val bad = ArrayList<String>()
        val data = File("build/move-xyz-data").also { it.deleteRecursively(); it.mkdirs() }
        val shots = File("build/move-xyz-shots").apply { mkdirs() }
        System.setProperty("am.data", data.absolutePath)
        for ((width, height) in listOf(1024 to 700, 1280 to 800, 1728 to 1080)) {
            runSkikoComposeUiTest(size = Size(width.toFloat(), height.toFloat())) {
                val app = DeskAppState()
                setContent { DeskApp(app) }
                val id = app.store.create(Scene.parse(File("../testdata/scenes/styles.xml").readText()))
                runBlocking { app.openNow(id) }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                mainClock.advanceTimeBy(1000)
                val editor = app.editor!!
                runOnIdle { editor.settings.moveXyzRotation = true; editor.selectedId = editor.scene.layers.last().id; editor.panel = EditorPanel.MoveTransform; editor.transformTab = 0 }
                mainClock.advanceTimeBy(800)
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("move-xyz-${width}x$height.png"))
                for (name in listOf("X", "Y", "Z", "ROT X", "ROT Y", "ROT Z", "Drag here to move the layer")) {
                    val all = onAllNodesWithText(name, substring = false)
                    val boxes = (0 until all.fetchSemanticsNodes().size).map { all[it].getBoundsInRoot() }
                    val box = boxes.maxByOrNull { it.bottom.value } ?: run { bad.add("$name missing ${width}x$height"); continue }
                    if (box.bottom.value > height || box.right.value > width || box.bottom.value - box.top.value < 6f) bad.add("$name ${width}x$height $box")
                }
                runOnIdle { editor.settings.moveXyzRotation = false }
                mainClock.advanceTimeBy(800)
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("move-plain-${width}x$height.png"))
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}
