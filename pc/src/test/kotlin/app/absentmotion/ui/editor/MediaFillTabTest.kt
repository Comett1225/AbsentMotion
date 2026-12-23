package app.absentmotion.ui.editor

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class MediaFillTabTest {
    @Test fun theEmptyMediaTabLeavesNoFillColorKeyframeTarget() {
        System.setProperty("am.data", File("build/media-fill-tab-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val app = DeskAppState()
        val id = app.store.create(Scene.parse("""<scene title="m" width="640" height="360" fps="30" totalTime="2000">
            <shape id="1" startTime="0" endTime="2000" s=".rect" fillType="color"><fillColor value="#ffff0000"/><property name="size" type="vec2" value="80,80"/></shape></scene>"""))
        val state = runBlocking { app.openNow(id)!! }
        try {
            state.selectedId = 1
            state.panel = EditorPanel.ColorFill
            runSkikoComposeUiTest(size = Size(1150f, 600f)) {
                setContent { CompositionLocalProvider(LocalEditorScope provides rememberCoroutineScope()) { LayerPanel(state, Modifier.size(1150.dp, 600.dp)) } }
                waitForIdle()
                runOnIdle { assertEquals(PropRef.FillColor, state.keyTarget?.ref) }
                onNodeWithContentDescription("Media").performClick()
                waitForIdle()
                runOnIdle { assertNull(state.keyTarget) }
            }
        } finally {
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }
}
