package app.absentmotion.editor

import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.SpriteCrop
import app.absentmotion.model.SpriteFrame
import app.absentmotion.model.SpriteSpeeds
import app.absentmotion.model.SpriteState
import app.absentmotion.model.SpriteTrigger
import app.absentmotion.model.imageUris
import app.absentmotion.model.keyframes
import app.absentmotion.model.mapMediaUris
import app.absentmotion.model.mediaUris
import app.absentmotion.model.sheetFrames
import app.absentmotion.model.spriteSpeeds
import app.absentmotion.model.spriteStates
import app.absentmotion.model.walkForEngine
import app.absentmotion.model.withSpriteStates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class SpriteControllerTest {
    private fun scene(effects: String, location: String = """<location value="540,540,0"/>""") = Scene.parse("""<scene width="1080" height="1080" fps="30" totalTime="4000">
        <shape id="1" s=".rect" startTime="0" endTime="4000" fillType="media" fillImage="amproj:idle.png">
            <transform>$location</transform>
            $effects
        </shape>
        <nullobj id="2" startTime="0" endTime="4000"><transform><location value="700,540,0"/><rotation value="45"/></transform>
            <effect id="absent.collider2d" hidden="false"><property name="shape" type="float" value="2"/><property name="width" type="float" value="100"/><property name="height" type="float" value="100"/></effect>
        </nullobj>
    </scene>""")

    private val controller = """<effect id="absent.spritecontroller" hidden="false"><property name="walkSpeed" type="float" value="300"/>
        <property name="run" type="bool" value="true"/><property name="runSpeed" type="float" value="500"/></effect>"""

    private fun drive(from: Steer, frames: Int, dx: Float, dy: Float, speed: Float, walls: List<FloatArray> = emptyList(), radius: Float = 20f) =
        (1..frames).runningFold(from) { s, _ -> s.step(dx, dy, speed, 1 / 30f, walls, radius) }

    @Test fun statesLiveInTheEffectAndKeepTheirMedia() {
        val states = listOf(
            SpriteState("idle", "Idle", SpriteTrigger.Idle, 6f, frames = listOf(SpriteFrame("amproj:idle.png"))),
            SpriteState("left", "Walk Left", SpriteTrigger.Left, 8f, frames = listOf(SpriteFrame("amproj:sheet.png", SpriteCrop(0f, 0.25f, 0.5f, 0.5f)))),
        )
        val back = Scene.parse(scene(controller).update(1L) { it.withSpriteStates(states) }.toXml())
        val layer = back.layer(1L)!!
        assertEquals(states, layer.spriteStates)
        assertEquals(SpriteSpeeds(300f, 500f, null, 0.8f), layer.spriteSpeeds)
        assertEquals(setOf("amproj:idle.png", "amproj:sheet.png"), back.node.imageUris())
        assertEquals(back.node.imageUris(), back.node.walkForEngine().images)
        assertTrue("amproj:sheet.png" in back.node.mediaUris())
        assertEquals(setOf("file:///s/idle.png", "file:///s/sheet.png"), Scene(back.node.mapMediaUris { it.replace("amproj:", "file:///s/") }).node.imageUris())
        val cells = sheetFrames("amproj:s.png", 4, 2, listOf(0 to 1, 3 to 1))
        assertEquals(listOf(SpriteCrop(0f, 0.5f, 0.25f, 1f), SpriteCrop(0.75f, 0.5f, 1f, 1f)), cells.map { it.crop })
    }

    @Test fun walksAtItsOwnSpeedWithAShortRampAndRunsAndSprintsFaster() {
        val path = drive(Steer(0f, 0f), 60, 1f, 0f, 300f)
        assertTrue(path[1].x in 0.1f..9.9f)
        assertEquals(300f, path.last().vx, 0.01f)
        assertEquals(300f, path[40].x - path[10].x, 0.5f)
        val stop = drive(path.last(), 30, 0f, 0f, 300f)
        assertEquals(0f, stop.last().vx, 0.001f)
        assertTrue(stop.last().x - path.last().x in 5f..15f)
        val diagonal = drive(Steer(0f, 0f), 30, 1f, 1f, 300f).last()
        assertEquals(300f, hypot(diagonal.vx, diagonal.vy), 0.01f)
        val speeds = SpriteSpeeds(300f, 500f, 800f, 1f)
        assertEquals(300f, speeds.pick(run = false, sprint = false))
        assertEquals(500f, speeds.pick(run = true, sprint = false))
        assertEquals(800f, speeds.pick(run = true, sprint = true))
        assertEquals(500f, speeds.copy(sprint = null).pick(run = false, sprint = true))
        assertEquals(300f, speeds.copy(run = null, sprint = null).pick(run = true, sprint = true))
        assertEquals(1f to 0f, stickDirection(0.9f, 0.1f))
        assertEquals(0f to 0f, stickDirection(0.1f, 0.05f))
    }

    @Test fun collidersStopTheCharacterAndItSlidesAlongThem() {
        val wall = floatArrayOf(100f, -500f, 200f, -500f, 200f, 500f, 100f, 500f)
        val blocked = drive(Steer(0f, 0f), 60, 1f, 0f, 300f, listOf(wall)).last()
        assertEquals(80f, blocked.x, 0.01f)
        val slid = drive(Steer(0f, 0f), 60, 1f, 1f, 300f, listOf(wall)).last()
        assertEquals(80f, slid.x, 0.01f)
        assertTrue(slid.y > 300f)
        val round = scene(controller).colliders(1000, skip = 1L).single()
        assertEquals(64, round.size)
        val rolled = drive(Steer(540f, 545f), 90, 1f, 0f, 300f, listOf(round), radius = 20f)
        assertTrue(rolled.all { hypot(it.x - 700f, it.y - 540f) >= 69.5f })
        assertTrue(rolled.last().x > 760f)
        val square = floatArrayOf(-50f, -50f, 50f, -50f, 50f, 50f, -50f, 50f)
        assertEquals(-70f to 0f, pushOut(-60f, 0f, 20f, square))
        assertEquals(-70f to 0f, pushOut(-45f, 0f, 20f, square))
    }

    @Test fun recordingReplacesOnlyTheRecordedRange() {
        val keyed = scene(controller, """<location><kf t="0.0" v="100,100,0"/><kf t="0.5" v="200,100,0"/><kf t="0.9" v="300,300,0"/></location>""")
        val points = (30..60).map { SteerPoint(it, 100f + (it - 30) * 10f, 400f) }
        val layer = keyed.layer(1L)!!.withSteeredPath(points, keyed, 0.35f)
        val keys = layer.keyframes(PropRef.Location)
        val first = keyed.frameTime(30) / 4000f
        val last = keyed.frameTime(60) / 4000f
        assertEquals("100,100,0", keys.first().v)
        assertEquals(0.9f, keys.last().t, 1e-4f)
        val inside = keys.filter { it.t in first - 0.01f..last + 0.01f }
        assertEquals(2, inside.size)
        assertEquals(listOf(100f, 400f), inside.first().v.split(',').take(2).map { it.toFloat() })
        assertEquals(listOf(400f, 400f), inside.last().v.split(',').take(2).map { it.toFloat() })
        assertTrue(keys.none { it.t == 0.5f })
        val still = scene(controller).layer(1L)!!.withSteeredPath(points, keyed, 0.35f).keyframes(PropRef.Location)
        assertEquals(2, still.size)
    }

    private fun walk(frames: IntRange, y: Float, step: Float = 10f, x0: Float = 100f) = frames.map { SteerPoint(it, x0 + (it - frames.first) * step, y) }

    @Test fun recordingAgainReplacesTheOldTakeWithoutMixing() {
        val start = scene(controller)
        val once = start.update(1L) { it.withSteeredPath(walk(0..119, 200f), start, 0.35f) }
        val twice = once.update(1L) { it.withSteeredPath(walk(0..119, 800f, 5f), once, 0.35f) }
        val keys = twice.layer(1L)!!.keyframes(PropRef.Location)
        assertTrue(keys.all { it.gen == SpriteKeyTag })
        assertTrue(keys.all { it.v.split(',')[1].toFloat() == 800f })
        assertTrue(Scene.parse(twice.toXml()).layer(1L)!!.keyframes(PropRef.Location).all { it.gen == SpriteKeyTag })
    }

    @Test fun recordingPartOfATakeCarriesTheRestOnFromWhereItStopped() {
        val start = scene(controller)
        val once = start.update(1L) { it.withSteeredPath(walk(0..119, 200f), start, 0.35f) }
        val middle = walk(30..59, 600f, 0f, 400f)
        val layer = once.layer(1L)!!.withSteeredPath(middle, once, 0.35f)
        val keys = layer.keyframes(PropRef.Location)
        val stop = once.frameTime(59) / 4000f
        val after = keys.filter { it.t > stop + 0.01f }
        assertTrue(after.isNotEmpty())
        assertTrue(after.all { it.v.split(',')[1].toFloat() == 600f })
        val oldEnd = once.layer(1L)!!.keyframes(PropRef.Location).last().v.split(',')[0].toFloat()
        val shift = 400f - (100f + 59 * 10f)
        assertEquals(oldEnd + shift, keys.last().v.split(',')[0].toFloat(), 0.5f)
    }

    @Test fun livePreviewHoldsTheNewPositionPastThePlayhead() {
        val start = scene(controller)
        val once = start.update(1L) { it.withSteeredPath(walk(0..119, 200f), start, 0.35f) }
        val live = once.layer(1L)!!.withSteeredPath(walk(0..40, 900f), once, -1f, live = true).keyframes(PropRef.Location)
        assertTrue(live.last().t <= once.frameTime(40) / 4000f + 0.01f)
        assertTrue(live.all { it.v.split(',')[1].toFloat() == 900f })
    }

    @Test fun draggingAControllerPathMovesTheWholeWalk() {
        val start = scene(controller)
        val walked = start.update(1L) { it.withSteeredPath(walk(0..90, 300f), start, 0.35f) }
        val layer = walked.layer(1L)!!
        val before = layer.keyframes(PropRef.Location)
        val at = layer.at(1500, walked.fps)
        val here = at.location
        val moved = at.withTransform("location", here[0] + 50f, here[1] - 40f, here[2]).keyframes(PropRef.Location)
        assertEquals(before.size, moved.size)
        before.zip(moved).forEach { (a, b) ->
            val x = a.v.split(',').map { it.toFloat() }
            val y = b.v.split(',').map { it.toFloat() }
            assertEquals(x[0] + 50f, y[0], 0.01f)
            assertEquals(x[1] - 40f, y[1], 0.01f)
        }
    }
}
