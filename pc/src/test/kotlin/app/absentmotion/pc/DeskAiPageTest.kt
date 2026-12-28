package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ai.AiAction
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.model.Scene
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskAiPageTest {
    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val out = ArrayList<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
        return out.single()
    }

    @Test fun aiCardsHaveTheTextSizeOfTheOtherCards() {
        val saved = System.getProperty("am.data")
        System.setProperty("am.data", File("build/ai-page-${System.nanoTime()}").also { it.mkdirs() }.path)
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState()
                app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(Scene.parse("""<scene width="320" height="240" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" s=".rect"/></scene>"""))); app.engine.awaitEffects() }
                runOnIdle { app.editor!!.selectedId = 1; app.editor!!.effectBrowserOpen = true }
                mainClock.advanceTimeBy(1000)
                waitForIdle()
                onAllNodesWithText("AI").onFirst().performClick()
                mainClock.advanceTimeBy(1000)
                waitForIdle()
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/ui-shots").also { it.mkdirs() }.resolve("ai-page.png"))
                for (action in listOf(AiAction.Enhance, AiAction.Video, AiAction.Stems)) {
                    val title = onAllNodesWithText(Strings.get(action.title), useUnmergedTree = true).onFirst().layout()
                    assertEquals(12.sp, title.layoutInput.style.fontSize)
                    assertFalse("${Strings.get(action.title)} fits", title.hasVisualOverflow)
                }
                val note = onAllNodesWithText(Strings.get(R.string.ai_select_audio_layer), useUnmergedTree = true).onFirst().layout()
                assertFalse("the note fits", note.hasVisualOverflow)
            }
        } finally {
            if (saved == null) System.clearProperty("am.data") else System.setProperty("am.data", saved)
        }
    }
}
