package app.absentmotion.pc

import android.content.Desk
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.engine.EngineThread
import app.absentmotion.engine.FONT_WEIGHT_EFFECT
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.prepareText
import app.absentmotion.model.FONT_AXIS
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class FontAxesDeskTest {
    private val w = 900
    private val h = 200
    private val fonts = File("../testdata/fonts").canonicalFile

    private fun data(name: String): File = File("build/font-axes-$name").canonicalFile.also {
        it.deleteRecursively()
        File(it, "files/fonts/imported").mkdirs()
        System.setProperty("am.data", it.path)
    }

    private fun text(font: String, extra: String = "", content: String = "AXIS TEST", id: Int = 1, y: Int = h / 2) =
        """<text id="$id" startTime="0" endTime="1000" fillType="color" size="20" font="${font.replace("&", "&amp;")}" wrapWidth="${w - 40}" align="center">""" +
            """<transform><location value="${w / 2},$y,0"/></transform><fillColor value="#ffffffff"/><content>$content</content>$extra</text>"""

    private fun scene(vararg texts: String) = """<scene title="t" width="$w" height="$h" fps="30" totalTime="1000" bgcolor="#ff000000">${texts.joinToString("")}</scene>"""

    private fun axis(tag: String, value: Float) = """<property name="$FONT_AXIS$tag" type="float" value="$value"/>"""

    private fun ink(p: ByteArray): Long = (p.indices step 4).sumOf { (p[it].toInt() and 255).toLong() }

    private fun span(p: ByteArray): Int {
        val lit = (0 until w).filter { x -> (0 until h).any { y -> (p[(y * w + x) * 4].toInt() and 255) > 100 } }
        return lit.last() - lit.first()
    }

    @Test fun axisSettingsChangeTheLettersAndTextWithoutThemStaysTheSame() = runBlocking {
        val dir = data("render")
        val library = FontLibrary(Context())
        val woff2 = library.importAll(android.net.Uri.fromFile(File(fonts, "AxisTest.woff2"))).fonts.single()
        val orbitron = library.importAll(android.net.Uri.fromFile(File(fonts, "Orbitron-Variable.woff2"))).fonts.single()
        File(fonts, "AxisTest.ttf").copyTo(File(dir, "files/fonts/imported/AxisPlain.ttf"))
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.find(FONT_WEIGHT_EFFECT) != null }
            suspend fun render(xml: String, ms: Int = 0) = checkNotNull(engine.exportSession(xml) { still(ms, w, h) })
            val roboto = "googlefonts?name=Roboto&weight=400"
            val plain = render(scene(text(roboto, content = "Weight")))
            val effect = { v: Int -> """<effect id="$FONT_WEIGHT_EFFECT" hidden="false"><property name="weight" type="float" value="$v"/></effect>""" }
            assertTrue("Roboto ignores an axis it does not have", plain.contentEquals(render(scene(text(roboto, axis("wdth", 60f), content = "Weight")))))
            for (v in listOf(100, 900)) assertTrue("the Weight setting draws like Font Weight $v",
                render(scene(text(roboto, effect(v), content = "Weight"))).contentEquals(render(scene(text(roboto, axis("wght", v.toFloat()), content = "Weight")))))
            assertTrue("Weight 100 is thinner", ink(render(scene(text(roboto, axis("wght", 100f), content = "Weight")))) < ink(plain) * 0.8)
            val test = "imported?name=AxisPlain.ttf"
            val base = render(scene(text(test)))
            assertTrue("a WOFF2 import draws like the original file", base.contentEquals(render(scene(text(woff2.xml)))))
            assertTrue("a WOFF2 Orbitron draws like the built-in one",
                render(scene(text("googlefonts?name=Orbitron&weight=400", content = "Orbitron"))).contentEquals(render(scene(text(orbitron.xml, content = "Orbitron")))))
            assertTrue("Width 60 is narrower", span(render(scene(text(test, axis("wdth", 60f))))) < span(base) * 0.75)
            assertTrue("Width 150 is wider", span(render(scene(text(test, axis("wdth", 150f))))) > span(base) * 1.2)
            assertTrue("Weight 900 is heavier", ink(render(scene(text(test, axis("wght", 900f))))) > ink(base) * 1.3)
            assertFalse("a custom axis changes the letters", base.contentEquals(render(scene(text(test, axis("WAVE", 100f))))))
            val keyed = """<property name="${FONT_AXIS}wdth" type="float"><kf t="0" v="60"/><kf t="0.5" v="150"/></property>"""
            assertTrue("a keyframed axis starts at its first value", render(scene(text(test, keyed))).contentEquals(render(scene(text(test, axis("wdth", 60f))))))
            assertTrue("and moves to the next", render(scene(text(test, keyed)), 500).contentEquals(render(scene(text(test, axis("wdth", 150f))))))
            val prepared = library.prepareText(scene(text(roboto), text(test, id = 2)))
            assertFalse("text without axis settings is prepared as before", "_fontVariation" in prepared || "_fontAxes" in prepared)
        } finally { engine.close() }
    }

    @Test fun theFontPopupShowsWeightAndTheOtherAxesOnlyWhereTheyWork() {
        val dir = data("ui")
        File(fonts, "AxisTest.ttf").copyTo(File(dir, "files/fonts/imported/AxisTest.ttf"))
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val fontsUsed = listOf("googlefonts?name=Roboto&weight=400", "googlefonts?name=Oswald&weight=400", "googlefonts?name=Bebas Neue&weight=400", "imported?name=AxisTest.ttf")
            runBlocking { app.openNow(app.store.create(Scene.parse(scene(*fontsUsed.mapIndexed { i, f -> text(f, id = i + 1, y = 40 + i * 40) }.toTypedArray())))) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            fun open(id: Long, label: String) {
                runOnIdle { app.editor!!.selectedId = id; app.editor!!.panel = EditorPanel.EditText }
                mainClock.advanceTimeBy(600)
                onAllNodesWithText(label, substring = true).filter(hasClickAction()).onFirst().performClick()
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Show All Fonts").fetchSemanticsNodes().isNotEmpty() }
                mainClock.advanceTimeBy(600)
            }
            fun close(label: String) {
                onAllNodesWithText(label, substring = true).filter(hasClickAction()).onFirst().performClick()
                mainClock.advanceTimeBy(400)
            }
            fun shown(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            open(1, "Roboto Regular")
            waitUntil(timeoutMillis = 5_000) { shown("Weight") }
            assertFalse(shown("Advanced"))
            onAllNodesWithContentDescription("Add keyframe").onFirst().performClick()
            mainClock.advanceTimeBy(300)
            runOnIdle { assertTrue(app.editor!!.scene.layers.first { it.id == 1L }.node.children.any { it["name"] == "${FONT_AXIS}wght" && it.children.any { k -> k.name == "kf" } }) }
            close("Roboto Regular")
            open(2, "Oswald Regular")
            waitUntil(timeoutMillis = 5_000) { shown("Weight") }
            assertTrue(shown("400"))
            close("Oswald Regular")
            open(3, "Bebas Neue")
            mainClock.advanceTimeBy(1000)
            assertFalse(shown("Weight"))
            close("Bebas Neue")
            open(4, "AxisTest")
            waitUntil(timeoutMillis = 5_000) { shown("Advanced") }
            assertTrue(shown("Weight"))
            onNodeWithText("Advanced").performClick()
            mainClock.advanceTimeBy(300)
            for (name in listOf("Width", "Slant", "Wave")) onNodeWithText(name).assertExists()
            runBlocking { app.closeEditor() }
        }
    }
}
