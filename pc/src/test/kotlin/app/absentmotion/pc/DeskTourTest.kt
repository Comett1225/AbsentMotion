package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.i18n.AppText
import app.absentmotion.ui.editor.DeskGear
import app.absentmotion.ui.tutorial.DeskTourSteps
import app.absentmotion.ui.tutorial.Tutorial
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskTourTest {
    @Test fun everyStepSpotlightsTheDesktopControls() {
        val data = Files.createTempDirectory(File("build").toPath(), "desk-tour-").toFile()
        val previousData = System.getProperty("am.data")
        val previousOffer = Tutorial.offerDismissed
        System.setProperty("am.data", data.absolutePath)
        val shots = File(System.getenv("AM_TOUR_SHOTS") ?: "build/ui-shots/tour").apply { mkdirs() }
        try {
            runSkikoComposeUiTest(size = Size(1440f, 900f)) {
                val app = DeskAppState()
                val captured = mutableListOf<String>()
                fun root() = onAllNodes(isRoot()).onFirst()
                fun shot() = root().captureToImage().toAwtImage()
                fun clickAt(point: Offset) = root().performMouseInput { click(point) }
                fun clickTarget(id: String) = clickAt(runOnIdle { Tutorial.bounds(id).first().center })
                fun button(id: Int) = onNodeWithText(AppText.get(id)).performMouseInput { click() }
                fun next() = button(R.string.tutorial_next)
                fun help() = button(R.string.tutorial_do_it)
                fun inspect(step: String, vararg targets: String, save: Boolean = true) {
                    waitUntil(timeoutMillis = 20_000) { app.editor != null && app.settings.tutorialStep == step }
                    waitUntil(timeoutMillis = 10_000) { targets.all { Tutorial.bounds(it).isNotEmpty() } }
                    root().performMouseInput { moveTo(Offset(700f, 22f)) }
                    mainClock.advanceTimeBy(450)
                    val tour = runOnIdle { checkNotNull(Tutorial.tour) }
                    val holes = runOnIdle {
                        assertEquals(step, tour.step.id)
                        assertEquals(targets.toSet(), tour.targets().filter { Tutorial.bounds(it).isNotEmpty() }.toSet())
                        (targets.toList() + tour.allowed()).distinct().flatMap { target -> Tutorial.bounds(target).map { target to it } }
                    }
                    val guided = shot()
                    runOnIdle { Tutorial.tour = null }
                    val plain = shot()
                    runOnIdle { Tutorial.tour = tour }
                    holes.forEach { (target, rect) ->
                        assertTrue("$step/$target is inside the window: $rect", rect.left >= 0f && rect.top >= 0f &&
                            rect.right <= guided.width && rect.bottom <= guided.height && rect.width > 0 && rect.height > 0)
                        assertTrue("$step/$target has a visible hole: $rect", retention(guided, plain, rect.inflate(-4f)) > 0.72)
                    }
                    assertTrue("$step darkens pixels outside the holes", darkenedPixels(guided, plain, holes.map { it.second }) > 40)
                    if (save) {
                        captured += step
                        ImageIO.write(guided, "png", shots.resolve("%02d-%s.png".format(tour.index + 1, step)))
                    }
                }

                setContent { DeskApp(app) }
                runOnIdle { Tutorial.start(resume = false) }
                inspect("welcome")
                clickTarget("export")
                runOnIdle { assertFalse(app.editor!!.exportOpen) }
                next()
                inspect("screen", "lib_rail", "inspector", "timeline")
                next()
                inspect("picture", "lib_media_files", "lib_tab_media")
                help()
                inspect("gestures", "preview")
                help()
                inspect("timeline", "ruler", "play")
                val clip = runOnIdle { Tutorial.bounds("clip_media").minBy { it.left } }
                fun rulerAt(fraction: Float) {
                    val ruler = runOnIdle { Tutorial.bounds("ruler").single() }
                    clickAt(Offset(clip.left + clip.width * fraction, ruler.center.y))
                }
                rulerAt(0.35f)
                inspect("split", "tool_split")
                clickTarget("tool_split")
                inspect("text", "lib_tab_text", save = false)
                clickTarget("lib_tab_text")
                inspect("text", "lib_text", "lib_tab_text", save = false)
                clickTarget("lib_text")
                inspect("text", "text_field", "text_done")
                clickTarget("text_field")
                onNode(hasSetTextAction() and isFocused()).performTextInput("Tour")
                clickTarget("text_done")
                inspect("keyframes", "tool_transform", save = false)
                clickTarget("tool_transform")
                inspect("keyframes", "keyframe", "ruler")
                clickTarget("keyframe")
                inspect("keyframes", "ruler", "pad", "keyframe", save = false)
                help()
                inspect("easing", "easing")
                clickTarget("easing")
                inspect("easing", "easing_graph", "back", save = false)
                clickTarget("back")
                inspect("effect", "back", save = false)
                clickTarget("back")
                inspect("effect", "tool_effects", save = false)
                clickTarget("tool_effects")
                inspect("effect", "effect_add", save = false)
                clickTarget("effect_add")
                inspect("effect", "effect_search", save = false)
                clickTarget("effect_search")
                onNode(hasSetTextAction() and isFocused()).performTextInput("Vignette")
                inspect("effect", "effect_choice", "effect_search")
                clickTarget("effect_choice")
                inspect("effect", "effect_adjust", save = false)
                val control = runOnIdle { Tutorial.bounds("effect_adjust").single() }
                root().performMouseInput {
                    moveTo(Offset(control.center.x, control.top + 24f))
                    press()
                    moveBy(Offset(40f, 0f))
                    release()
                }
                inspect("motion", "back", save = false)
                clickTarget("back")
                inspect("motion", "back", save = false)
                clickTarget("back")
                inspect("motion", "animate", save = false)
                clickTarget("animate")
                inspect("motion", "animation_choices", "animation_tabs")
                button(R.string.motion_fade)
                inspect("sound", "lib_tab_audio", save = false)
                clickTarget("lib_tab_audio")
                inspect("sound", "lib_audio_files", "lib_tab_audio")
                help()
                inspect("undo", "undo")
                clickTarget("undo")
                inspect("undo", "redo", save = false)
                clickTarget("redo")
                inspect("safety", "gear")
                clickTarget("gear")
                runOnIdle { assertFalse(DeskGear.open) }
                next()
                inspect("export", "export", save = false)
                help()
                inspect("export", "export_close")
                clickAt(Offset(20f, 70f))
                runOnIdle { assertTrue(app.editor!!.exportOpen) }
                clickTarget("export_close")
                inspect("finish")
                assertEquals(DeskTourSteps.all.map { it.id }, captured)
                button(R.string.tutorial_finish)
                waitUntil { !Tutorial.running }
            }
        } finally {
            Tutorial.tour = null
            Tutorial.request = null
            Tutorial.offerDismissed = previousOffer
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }

    private fun retention(guided: BufferedImage, plain: BufferedImage, rect: Rect): Double {
        val ratios = samples(guided, plain, rect, 3).sorted().toList()
        return ratios.getOrElse(ratios.size * 3 / 4) { 0.0 }
    }

    private fun darkenedPixels(guided: BufferedImage, plain: BufferedImage, holes: List<Rect>): Int {
        var count = 0
        for (y in 5 until guided.height step 8) for (x in 5 until guided.width step 8) {
            if (holes.none { it.inflate(6f).contains(Offset(x.toFloat(), y.toFloat())) } && ratio(guided, plain, x, y) in 0.37..0.57) count++
        }
        return count
    }

    private fun samples(guided: BufferedImage, plain: BufferedImage, rect: Rect, step: Int) = sequence {
        for (y in rect.top.toInt().coerceAtLeast(0) until rect.bottom.toInt().coerceAtMost(guided.height) step step) {
            for (x in rect.left.toInt().coerceAtLeast(0) until rect.right.toInt().coerceAtMost(guided.width) step step) {
                ratio(guided, plain, x, y).takeIf { it >= 0 }?.let { yield(it) }
            }
        }
    }

    private fun ratio(guided: BufferedImage, plain: BufferedImage, x: Int, y: Int): Double {
        val base = plain.getRGB(x, y)
        val filtered = guided.getRGB(x, y)
        val original = ((base shr 8) and 255) + (base and 255)
        if (original < 28) return -1.0
        return (((filtered shr 8) and 255) + (filtered and 255)).toDouble() / original
    }
}
