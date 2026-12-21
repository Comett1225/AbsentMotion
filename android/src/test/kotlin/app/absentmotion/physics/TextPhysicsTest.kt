package app.absentmotion.physics

import app.absentmotion.editor.PhysicsTextCache
import app.absentmotion.editor.TEXT_PHYSICS_EFFECT
import app.absentmotion.editor.hasTextPhysics
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TextPhysicsTest {
    private val sampleGlyphs = listOf(
        TextGlyphBox(0, -140.0, -30.0, -90.0, 30.0),
        TextGlyphBox(1, -80.0, -30.0, -30.0, 30.0),
        TextGlyphBox(2, -20.0, -30.0, 30.0, 30.0),
        TextGlyphBox(3, 40.0, -30.0, 90.0, 30.0),
        TextGlyphBox(4, 100.0, -30.0, 150.0, 30.0),
    )

    private fun startAffine(x: Double = 540.0, y: Double = 300.0) =
        Affine2D.fromPlace(x, y, 0.0, 0.0, 1.0, 1.0, 0.0)

    @Test fun nothingMovesBeforeStartTime() {
        val sim = TextPhysicsSimulation(
            sampleGlyphs,
            startAffine(),
            TextPhysicsParams(startMs = 500.0, floorY = 700.0),
            TextPhysicsCollider.Floor(700.0),
        )
        assertNull(sim.sample(0.0))
        assertNull(sim.sample(250.0))
        assertNull(sim.sample(500.0))
        val after = sim.sample(650.0)
        assertNotNull(after)
        assertTrue(after!![1] > 0f)
    }

    @Test fun sameFrameIsDeterministicAcrossScrubAndFreshRuns() {
        val params = TextPhysicsParams(startMs = 200.0, floorY = 650.0, solidUntilImpact = true, shatterForce = 3.5, bounce = 0.5, spin = 1.5, seed = 7)
        val simA = TextPhysicsSimulation(sampleGlyphs, startAffine(), params, TextPhysicsCollider.Floor(650.0))
        val simB = TextPhysicsSimulation(sampleGlyphs, startAffine(), params, TextPhysicsCollider.Floor(650.0))

        val first = simA.sample(1100.0)!!
        simA.sample(350.0)
        simA.sample(1600.0)
        val scrubbed = simA.sample(1100.0)!!
        val fresh = simB.sample(1100.0)!!

        assertArrayEquals(first, scrubbed, 0f)
        assertArrayEquals(first, fresh, 0f)
    }

    @Test fun solidTextMovesTogetherThenShattersIntoSeparateLettersOnImpact() {
        val params = TextPhysicsParams(startMs = 0.0, gravity = 15.0, floorY = 600.0, solidUntilImpact = true, shatterForce = 4.0, bounce = 0.55, spin = 1.8, seed = 3)
        val sim = TextPhysicsSimulation(sampleGlyphs, startAffine(540.0, 200.0), params, TextPhysicsCollider.Floor(600.0))

        val falling = sim.sample(200.0)!!
        for (i in 1 until sampleGlyphs.size) {
            assertEquals(falling[0], falling[i * 4 + 0], 1e-3f)
            assertEquals(falling[1], falling[i * 4 + 1], 1e-3f)
            assertEquals(falling[2], falling[i * 4 + 2], 1e-3f)
        }
        assertTrue(falling[1] > 10f)

        val shattered = sim.sample(950.0)!!
        val dxRange = sampleGlyphs.map { shattered[it.index * 4 + 0] }
        val rotRange = sampleGlyphs.map { shattered[it.index * 4 + 2] }
        assertTrue("letters should scatter horizontally: $dxRange", dxRange.max() - dxRange.min() > 20f)
        assertTrue("letters should spin separately: $rotRange", rotRange.max() - rotRange.min() > 10f)
    }

    @Test fun nonSolidLettersFallAndScatterOnImpact() {
        val params = TextPhysicsParams(startMs = 0.0, gravity = 15.0, floorY = 600.0, solidUntilImpact = false, shatterForce = 3.0, bounce = 0.5, spin = 1.2, seed = 5)
        val sim = TextPhysicsSimulation(sampleGlyphs, startAffine(540.0, 200.0), params, TextPhysicsCollider.Floor(600.0))
        val after = sim.sample(900.0)!!
        val spread = sampleGlyphs.map { after[it.index * 4 + 0] }
        assertTrue("letters should separate after impact: $spread", spread.max() - spread.min() > 15f)
    }

    @Test fun gravityDirectionChangesFallVector() {
        val right = TextPhysicsSimulation(
            sampleGlyphs,
            startAffine(200.0, 300.0),
            TextPhysicsParams(startMs = 0.0, gravity = 12.0, gravityAngleDeg = 0.0, floorY = 2000.0, solidUntilImpact = true),
            TextPhysicsCollider.Floor(2000.0),
        ).sample(300.0)!!
        assertTrue(right[0] > 20f)
        assertTrue(abs(right[1]) < 1f)

        val up = TextPhysicsSimulation(
            sampleGlyphs,
            startAffine(200.0, 600.0),
            TextPhysicsParams(startMs = 0.0, gravity = 12.0, gravityAngleDeg = -90.0, floorY = 2000.0, solidUntilImpact = true),
            TextPhysicsCollider.Floor(2000.0),
        ).sample(300.0)!!
        assertTrue(up[1] < -20f)
        assertTrue(abs(up[0]) < 1f)
    }

    @Test fun customColliderLayerStopsTextAboveFloor() {
        val bar = PhysicsBody(99L, PhysicsShape.Box, 600.0, 40.0, 540.0, 420.0, 0.0, 0, 100, fixed = true)
        val sim = TextPhysicsSimulation(
            sampleGlyphs,
            startAffine(540.0, 200.0),
            TextPhysicsParams(startMs = 0.0, gravity = 15.0, floorY = 950.0, solidUntilImpact = true, shatterForce = 2.0, bounce = 0.4, seed = 2),
            TextPhysicsCollider.BodyShape(bar),
        )
        val hit = sim.sample(700.0)!!
        val worldY = 200.0 + hit[1]
        assertTrue("letters should hit bar at 400 and stay well above floor 950, got $worldY", worldY < 500.0)
    }

    @Test fun fadeAfterImpactLowersOpacityAfterDelay() {
        val params = TextPhysicsParams(
            startMs = 0.0,
            gravity = 20.0,
            floorY = 450.0,
            solidUntilImpact = true,
            shatterForce = 1.0,
            bounce = 0.2,
            fadeAfterImpact = true,
            fadeDelaySec = 0.2,
            fadeDurationSec = 0.4,
        )
        val sim = TextPhysicsSimulation(sampleGlyphs, startAffine(540.0, 200.0), params, TextPhysicsCollider.Floor(450.0))
        val beforeHit = sim.sample(100.0)!!
        assertEquals(1f, beforeHit[3], 1e-4f)
        val midFade = sim.sample(900.0)!!
        assertTrue("expected partial fade, got ${midFade[3]}", midFade[3] in 0.0f..0.99f)
        val gone = sim.sample(1600.0)!!
        assertEquals(0f, gone[3], 1e-4f)
    }

    @Test fun cacheReusesSimulationOnForwardPlayAndInvalidatesOnChange() {
        fun makeScene(gravity: Float) = Scene.parse(
            """<scene width="800" height="600" fps="30" totalTime="2000">
                <text id="1" startTime="0" endTime="2000" wrapWidth="400" align="center" size="24">
                    <transform><location value="400,150,0"/></transform>
                    <content>HELLO</content>
                    <effect id="$TEXT_PHYSICS_EFFECT" hidden="false">
                        <property name="startTime" type="float" value="0.0"/>
                        <property name="gravity" type="float" value="$gravity"/>
                        <property name="floorY" type="float" value="0.8"/>
                    </effect>
                </text>
            </scene>""",
        )

        val sceneA = makeScene(12f)
        assertTrue(hasTextPhysics(sceneA.node))
        assertFalse(hasTextPhysics(XmlNode("scene")))

        val cache = PhysicsTextCache()
        var glyphQueries = 0
        var lastSet: FloatArray? = null
        val boxes = floatArrayOf(
            0f, -100f, -20f, -60f, 20f,
            1f, -50f, -20f, -10f, 20f,
            2f, 0f, -20f, 40f, 20f,
        )
        fun runAt(scene: Scene, ms: Int) = cache.apply(
            scene,
            ms,
            layerMatrix = { _, _ -> null },
            textGlyphs = { _, _ -> glyphQueries++; boxes },
            setTextGlyphs = { _, v -> lastSet = v; true },
        )

        runAt(sceneA, 0)
        assertNull(lastSet)
        assertEquals(0, glyphQueries)

        runAt(sceneA, 100)
        assertEquals(1, glyphQueries)
        assertNotNull(lastSet)

        runAt(sceneA, 200)
        runAt(sceneA, 300)
        runAt(sceneA, 400)
        assertEquals(1, glyphQueries)

        val sceneB = makeScene(25f)
        runAt(sceneB, 400)
        assertEquals(2, glyphQueries)
    }

    @Test fun moreTextPhysicsLayersThanCacheEntriesAreNotRebuiltEveryFrame() {
        val layers = (1..9).joinToString("") { i ->
            """<text id="$i" startTime="0" endTime="2000" wrapWidth="400" align="center" size="24">
                <transform><location value="${i * 80},150,0"/></transform>
                <content>HI</content>
                <effect id="$TEXT_PHYSICS_EFFECT" hidden="false"><property name="startTime" type="float" value="0.0"/></effect>
            </text>"""
        }
        val scene = Scene.parse("""<scene width="800" height="600" fps="30" totalTime="2000">$layers</scene>""")
        val cache = PhysicsTextCache()
        var builds = 0
        val boxes = floatArrayOf(0f, -20f, -20f, 0f, 20f, 1f, 0f, -20f, 20f, 20f)
        for (ms in listOf(100, 133, 166)) cache.apply(scene, ms, layerMatrix = { _, _ -> null }, textGlyphs = { _, _ -> builds++; boxes }, setTextGlyphs = { _, _ -> true })
        assertEquals(9, builds)
    }

    @Test fun screenEdgesKeepLettersInsideFrameForDownwardAndSidewaysGravity() {
        val width = 800.0
        val height = 600.0
        for (angle in listOf(90.0, 0.0, 180.0, -90.0)) {
            val sim = TextPhysicsSimulation(
                sampleGlyphs,
                startAffine(400.0, 300.0),
                TextPhysicsParams(
                    startMs = 0.0,
                    gravity = 25.0,
                    gravityAngleDeg = angle,
                    solidUntilImpact = true,
                    shatterForce = 6.0,
                    bounce = 0.5,
                    spin = 2.0,
                    seed = 11,
                ),
                TextPhysicsCollider.ScreenEdges(width, height),
            )
            val settled = sim.sample(3500.0)!!
            for (glyph in sampleGlyphs) {
                val x = 400.0 + glyph.centerX + settled[glyph.index * 4 + 0]
                val y = 300.0 + glyph.centerY + settled[glyph.index * 4 + 1]
                assertTrue("angle=$angle glyph=${glyph.index} escaped X: $x", x in 0.0..width)
                assertTrue("angle=$angle glyph=${glyph.index} escaped Y: $y", y in 0.0..height)
            }
        }
    }

    @Test fun cacheUsesScreenEdgesByDefaultAndGroupSizeWhenNested() {
        val boxes = floatArrayOf(
            0f, -60f, -20f, -20f, 20f,
            1f, -10f, -20f, 30f, 20f,
        )
        val topScene = Scene.parse(
            """<scene width="600" height="400" fps="30" totalTime="4000">
                <text id="1" startTime="0" endTime="4000" wrapWidth="200" align="center" size="24">
                    <transform><location value="300,150,0"/></transform>
                    <content>HI</content>
                    <effect id="$TEXT_PHYSICS_EFFECT" hidden="false">
                        <property name="startTime" type="float" value="0.0"/>
                        <property name="gravity" type="float" value="25.0"/>
                        <property name="gravityAngle" type="float" value="0.0"/>
                        <property name="shatterForce" type="float" value="5.0"/>
                    </effect>
                </text>
            </scene>""",
        )
        var topOut: FloatArray? = null
        PhysicsTextCache().apply(
            topScene,
            3000,
            layerMatrix = { _, _ -> null },
            textGlyphs = { _, _ -> boxes },
            setTextGlyphs = { _, v -> topOut = v; true },
        )
        assertNotNull(topOut)
        assertTrue(300.0 - 40.0 + topOut!![0] in 0.0..600.0)
        assertTrue(300.0 + 10.0 + topOut!![4] in 0.0..600.0)

        val nestedScene = Scene.parse(
            """<scene width="1200" height="900" fps="30" totalTime="4000">
                <embedScene id="10" startTime="0" endTime="4000">
                    <transform><location value="600,450,0"/></transform>
                    <scene width="400" height="300" fps="30" totalTime="4000">
                        <text id="1" startTime="0" endTime="4000" wrapWidth="200" align="center" size="24">
                            <transform><location value="200,100,0"/></transform>
                            <content>HI</content>
                            <effect id="$TEXT_PHYSICS_EFFECT" hidden="false">
                                <property name="startTime" type="float" value="0.0"/>
                                <property name="gravity" type="float" value="25.0"/>
                                <property name="gravityAngle" type="float" value="0.0"/>
                                <property name="shatterForce" type="float" value="4.0"/>
                            </effect>
                        </text>
                    </scene>
                </embedScene>
            </scene>""",
        )
        var nestedOut: FloatArray? = null
        PhysicsTextCache().apply(
            nestedScene,
            3000,
            layerMatrix = { _, _ -> null },
            textGlyphs = { _, _ -> boxes },
            setTextGlyphs = { _, v -> nestedOut = v; true },
        )
        assertNotNull(nestedOut)
        assertTrue(200.0 - 40.0 + nestedOut!![0] in 0.0..400.0)
        assertTrue(200.0 + 10.0 + nestedOut!![4] in 0.0..400.0)
    }

    @Test fun extraCollider2dStopsTextMidFrameInvalidatesCacheSkipsSelfAndFollowsAnimation() {
        val boxes = floatArrayOf(
            0f, -60f, -20f, -20f, 20f,
            1f, -10f, -20f, 30f, 20f,
        )
        fun makeScene(
            colliderXml: String,
            colliderMode: Int = 2,
            selfCollider: String = "",
        ) = Scene.parse(
            """<scene width="800" height="900" fps="30" totalTime="4000">
                <text id="1" startTime="0" endTime="4000" wrapWidth="200" align="center" size="24">
                    <transform><location value="400,150,0"/></transform>
                    <content>HI</content>
                    $selfCollider
                    <effect id="$TEXT_PHYSICS_EFFECT" hidden="false">
                        <property name="startTime" type="float" value="0.0"/>
                        <property name="gravity" type="float" value="20.0"/>
                        <property name="gravityAngle" type="float" value="90.0"/>
                        <property name="colliderMode" type="float" value="$colliderMode.0"/>
                        <property name="shatterForce" type="float" value="0.5"/>
                        <property name="bounce" type="float" value="0.2"/>
                        <property name="spin" type="float" value="0.0"/>
                    </effect>
                </text>
                $colliderXml
            </scene>""",
        )

        val midCollider = """<nullobj id="2" startTime="0" endTime="4000">
            <transform><location value="400,420,0"/></transform>
            <effect id="absent.collider2d" hidden="false">
                <property name="shape" type="float" value="0"/>
                <property name="width" type="float" value="400"/>
                <property name="height" type="float" value="40"/>
            </effect>
        </nullobj>"""
        val lowCollider = """<nullobj id="2" startTime="0" endTime="4000">
            <transform><location value="400,680,0"/></transform>
            <effect id="absent.collider2d" hidden="false">
                <property name="shape" type="float" value="0"/>
                <property name="width" type="float" value="400"/>
                <property name="height" type="float" value="40"/>
            </effect>
        </nullobj>"""
        val selfCol = """<effect id="absent.collider2d" hidden="false">
            <property name="shape" type="float" value="0"/>
            <property name="width" type="float" value="300"/>
            <property name="height" type="float" value="100"/>
        </effect>"""

        val cache = PhysicsTextCache()
        var queries = 0
        fun sampleAt(scene: Scene, ms: Int): FloatArray {
            var out: FloatArray? = null
            cache.apply(
                scene,
                ms,
                layerMatrix = { _, _ -> null },
                textGlyphs = { _, _ -> queries++; boxes },
                setTextGlyphs = { _, v -> out = v; true },
            )
            return out!!
        }

        val blocked = sampleAt(makeScene(midCollider), 1500)
        assertEquals(1, queries)
        val blockedY = 150.0 + blocked[1]
        assertTrue("expected text to land on collider at 400, got $blockedY", blockedY in 300.0..410.0)

        val scrubbed = sampleAt(makeScene(midCollider), 1500)
        assertEquals(1, queries)
        assertArrayEquals(blocked, scrubbed, 0f)

        val moved = sampleAt(makeScene(lowCollider), 1500)
        assertEquals(2, queries)
        val movedY = 150.0 + moved[1]
        assertTrue("cache should invalidate when collider moves, got $movedY", movedY > 550.0)

        val floorWithSelfOnly = sampleAt(makeScene("", colliderMode = 2, selfCollider = selfCol), 1500)
        assertTrue("text should ignore its own collider2d", 150.0 + floorWithSelfOnly[1] > 750.0)

        val animatedCollider = """<nullobj id="2" startTime="0" endTime="4000">
            <transform>
                <location><kf t="0.0" v="400,320,0"/><kf t="1.0" v="400,620,0"/></location>
            </transform>
            <effect id="absent.collider2d" hidden="false">
                <property name="shape" type="float" value="0"/>
                <property name="width" type="float" value="400"/>
                <property name="height" type="float" value="40"/>
            </effect>
        </nullobj>"""
        val animScene = makeScene(animatedCollider)
        val animCache = PhysicsTextCache()
        var early: FloatArray? = null
        var late: FloatArray? = null
        animCache.apply(animScene, 600, { _, _ -> null }, { _, _ -> boxes }, { _, v -> early = v; true })
        animCache.apply(animScene, 2000, { _, _ -> null }, { _, _ -> boxes }, { _, v -> late = v; true })
        assertTrue(150.0 + early!![1] < 420.0)
        assertTrue(150.0 + late!![1] > 150.0 + early!![1] + 40.0)
    }
}
