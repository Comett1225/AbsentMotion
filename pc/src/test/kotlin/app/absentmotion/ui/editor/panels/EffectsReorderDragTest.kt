package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.absentmotion.R
import app.absentmotion.desk.DeskAppState
import app.absentmotion.i18n.AppText
import app.absentmotion.model.Scene
import app.absentmotion.model.effects
import app.absentmotion.ui.editor.LocalRail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class EffectsReorderDragTest {
    private fun checkDragReorders(rail: Boolean, name: String) {
        System.setProperty("am.data", File("build/$name").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val app = DeskAppState()
        val id = app.store.create(Scene.parse("""
            <scene title="fx" width="640" height="360" fps="30" totalTime="2000">
              <shape id="1" startTime="0" endTime="2000" s=".rect" fillType="color">
                <fillColor value="#ffffffff"/><property name="size" type="vec2" value="80,80"/>
                <effect id="absent.invert"/>
                <effect id="absent.gaussianblur"/>
              </shape>
            </scene>
        """.trimIndent()))
        val state = runBlocking { app.openNow(id)!! }
        try {
            state.selectedId = 1
            state.effectIndex = -1
            val gripLabel = AppText.get(R.string.effects_reorder)
            runSkikoComposeUiTest(size = Size(500f, 320f)) {
                setContent {
                    CompositionLocalProvider(LocalRail provides rail) {
                        EffectsPanel(state, Modifier.size(500.dp, 320.dp))
                    }
                }
                waitForIdle()
                val grips = onAllNodesWithContentDescription(gripLabel)
                val first = grips[0].getUnclippedBoundsInRoot()
                val second = grips[1].getUnclippedBoundsInRoot()
                val from = Offset((first.left.value + first.right.value) / 2f, (first.top.value + first.bottom.value) / 2f)
                val to = Offset(from.x, (second.top.value + second.bottom.value) / 2f)
                onRoot().performMouseInput {
                    moveTo(from)
                    press()
                    moveTo(Offset(from.x, (from.y + to.y) / 2f))
                    moveTo(to)
                    release()
                }
                mainClock.advanceTimeBy(500)
                waitForIdle()
            }
            assertEquals(listOf("absent.gaussianblur", "absent.invert"), state.selected!!.effects.map { it["id"] })
        } finally {
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }

    @Test fun mouseDragOnEffectGripReordersInPanelMode() = checkDragReorders(false, "fx-reorder-panel")

    @Test fun mouseDragOnEffectGripReordersInRailMode() = checkDragReorders(true, "fx-reorder-rail")
}
