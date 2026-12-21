package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GroupMotionBlurTest {
    private val root = File("..").canonicalFile
    private val blur = """<effect id="absent.motionblur" hidden="false"><property name="tune" type="float" value="1"/></effect>"""

    private fun group(child: String, start: Int = 0) = Scene.parse(
        """<scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#ff000000"><embedScene id="10" startTime="$start" endTime="4000">
        <transform><location value="200,200,0"/></transform><scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#00000000">$child</scene>$blur</embedScene></scene>"""
    )

    private fun shape(w: Int, h: Int, fx: String = "") = """<shape id="1" startTime="0" endTime="4000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform>
        <property name="size" type="vec2" value="$w,$h"/><fillColor value="#ffffffff"/>$fx</shape>"""

    @Test fun aBlurredGroupIsWholeOnItsFirstFrame() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(group(shape(100, 100), start = 1000), null)
            assertEquals(255, engine.render(1000, 400, 400).getRGB(200, 200) shr 8 and 255)
        }
    }

    @Test fun aBlurredGroupSmearsMovingContentWithoutGaps() {
        val oscillate = """<effect id="absent.oscillate" hidden="false"><property name="angle" type="float" value="0"/><property name="frequency" type="float" value="6"/><property name="magnitude" type="float" value="120"/></effect>"""
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(group(shape(16, 60, oscillate)), null)
            val image = engine.render(166, 400, 400)
            val row = IntArray(400) { image.getRGB(it, 200) shr 8 and 255 }
            val lit = row.indices.filter { row[it] > 4 }
            val gaps = (lit.first() + 1 until lit.last()).count { x -> row[x] + 12 < row[x - 1] && (x + 1..minOf(lit.last(), x + 12)).any { row[it] > row[x] + 12 } }
            assertEquals(0, gaps)
        }
    }

    @Test fun aLayerMovingFromItsFirstFrameIsSmearedBothWaysLikeInAlightMotion() {
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
            <transform><location><kf t="0" v="120,360,0"/><kf t="1" v="600,360,0"/></location></transform>
            <property name="size" type="vec2" value="30,30"/><fillColor value="#ffffffff"/>$blur</shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 720, 720)
            val lit = (0 until 720).filter { (image.getRGB(it, 360) shr 8 and 255) > 6 }
            assertEquals("left edge, Alight Motion 83", 83.0, lit.first().toDouble(), 3.0)
            assertEquals("right edge, Alight Motion 157", 157.0, lit.last().toDouble(), 3.0)
        }
    }

    @Test fun aLayerStandingStillUntilItsFirstKeyIsNotCarriedBack() {
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
            <transform><location><kf t="0.5" v="120,360,0"/><kf t="1" v="600,360,0"/></location></transform>
            <property name="size" type="vec2" value="30,30"/><fillColor value="#ffffffff"/>$blur</shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(490, 720, 720)
            val lit = (0 until 720).filter { (image.getRGB(it, 360) shr 8 and 255) > 6 }
            assertEquals("left edge stays at the still square's edge", 90.0, lit.first().toDouble(), 2.0)
        }
    }

    @Test fun aGlowingLayerIsMotionBlurredWhenPausedAndDrawnOnceWhilePlaying() {
        val glow = """<effect id="absent.glow" hidden="false"><property name="alpha" type="float" value="0"/></effect>"""
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
            <transform><location><kf t="0" v="120,360,0"/><kf t="1" v="600,360,0"/></location></transform>
            <property name="size" type="vec2" value="30,30"/><fillColor value="#ffffffff"/>$glow$blur</shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            val (paused, playing) = listOf(true, false).map { accurate ->
                engine.setScene(scene, null)
                engine.setAccurateBlur(accurate)
                val image = engine.render(500, 720, 720)
                (0 until 720).count { (image.getRGB(it, 360) shr 8 and 255) > 6 }
            }
            assertTrue("paused $paused playing $playing", paused > playing + 8)
        }
    }

    @Test fun aGlowingLayerIsStillMotionBlurredAndTheBackgroundStaysAsItWas() {
        val glow = """<effect id="absent.glow" hidden="false"><property name="alpha" type="float" value="0"/></effect>"""
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff203040"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
            <transform><location><kf t="0" v="120,360,0"/><kf t="1" v="600,360,0"/></location></transform>
            <property name="size" type="vec2" value="30,30"/><fillColor value="#ffffffff"/>$glow$blur</shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(500, 720, 720)
            val lit = (0 until 720).filter { (image.getRGB(it, 360) shr 8 and 255) > 0x40 }
            assertEquals("smeared width, 60 px square + 16 px blur", 76.0, (lit.last() - lit.first() + 1).toDouble(), 5.0)
            assertEquals(0xff203040.toInt(), image.getRGB(100, 100))
        }
    }

    @Test fun aFastThinGlowingLayerLeavesAnUnbrokenTrail() {
        val glow = """<effect id="absent.glow" hidden="false"><property name="alpha" type="float" value="0"/></effect>"""
        val marks = listOf("", glow).map { fx ->
            val scene = Scene.parse(
                """<scene width="1920" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <transform><location><kf t="0" v="-1140,100,0"/><kf t="1" v="3060,100,0"/></location></transform>
                <property name="size" type="vec2" value="1,1"/><fillColor value="#ffffffff"/>$fx$blur</shape></scene>"""
            )
            DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
                engine.setScene(scene, null)
                val image = engine.render(500, 1920, 200)
                val lit = (0 until 1920).map { (image.getRGB(it, 100) shr 8 and 255) > 0 }
                (1 until 1920).count { lit[it] && !lit[it - 1] }
            }
        }
        assertEquals("trail pieces without and with Glow", listOf(1, 1), marks)
    }

    @Test fun aRotationThatLeavesTheCentreStillIsBlurredWhenPausedAndDrawnOnceWhilePlaying() {
        fun scene(fx: String) = Scene.parse(
            """<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
            <transform><location value="200,200,0"/><rotation><kf t="0" v="0"/><kf t="1" v="180"/></rotation></transform>
            <property name="size" type="vec2" value="300,30"/><fillColor value="#ffffffff"/>$fx</shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            fun soft(fx: String, accurate: Boolean): Int {
                engine.setAccurateBlur(accurate)
                engine.setScene(scene(fx), null)
                val image = engine.render(500, 400, 400)
                return (0 until 720).count { a -> val r = Math.toRadians(a / 2.0); (image.getRGB((200 + 120 * Math.cos(r)).toInt(), (200 + 120 * Math.sin(r)).toInt()) shr 8 and 255) in 20..235 }
            }
            assertTrue(soft(blur, true) > soft("", true) + 8)
            assertEquals(soft("", false).toDouble(), soft(blur, false).toDouble(), 4.0)
        }
    }
}
