package app.absentmotion

import app.absentmotion.editor.place
import app.absentmotion.editor.rebased
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.applyCameraOrbit
import app.absentmotion.model.cameraOrbit
import app.absentmotion.model.localMoveStep
import app.absentmotion.model.orbitEffectiveCamera
import app.absentmotion.model.withCameraLookAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class CameraOrbitTest {
    private fun makeScene(targetRotY: Float = 0f, camPos: String = "360,360,-600"): Scene {
        val cam = XmlNode(
            "camera",
            linkedMapOf("id" to "1", "label" to "Camera 1", "startTime" to "0", "endTime" to "4000"),
            listOf(
                XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to camPos)))),
                XmlNode("fov", linkedMapOf("value" to "60")),
            ),
        )
        val target = XmlNode(
            "shape",
            linkedMapOf("id" to "2", "label" to "Target", "startTime" to "0", "endTime" to "4000", "s" to ".rect"),
            listOf(
                XmlNode(
                    "transform",
                    children = listOf(
                        XmlNode("location", linkedMapOf("value" to "360,360,0")),
                        XmlNode("tilt", linkedMapOf("value" to "0,$targetRotY")),
                    ),
                ),
            ),
        )
        return Scene(XmlNode("scene", linkedMapOf("width" to "720", "height" to "720", "fps" to "30", "totalTime" to "4000"), listOf(cam, target)))
    }

    @Test
    fun localMoveStepTransformsCameraAndLayerAxes() {
        val camZ = localMoveStep(isCamera = true, tiltX = 0f, tiltY = 90f, rawRotZ = 0f, dx = 0f, dy = 0f, dz = 100f)
        assertEquals(-100f, camZ[0], 0.01f)
        assertEquals(0f, camZ[1], 0.01f)
        assertEquals(0f, camZ[2], 0.01f)

        val camX = localMoveStep(isCamera = true, tiltX = 0f, tiltY = 90f, rawRotZ = 0f, dx = 100f, dy = 0f, dz = 0f)
        assertEquals(0f, camX[0], 0.01f)
        assertEquals(0f, camX[1], 0.01f)
        assertEquals(100f, camX[2], 0.01f)

        val layerX = localMoveStep(isCamera = false, tiltX = 0f, tiltY = 0f, rawRotZ = 90f, dx = 50f, dy = 0f, dz = 0f)
        assertEquals(0f, layerX[0], 0.01f)
        assertEquals(50f, layerX[1], 0.01f)
        assertEquals(0f, layerX[2], 0.01f)
    }

    @Test
    fun sphericalOrbitBindAnd360AzimuthElevationDistance() {
        val s0 = makeScene(targetRotY = 0f)
        val bound = s0.applyCameraOrbit(
            cameraId = 1L,
            timeMs = 0,
            enabled = true,
            targetId = 2L,
            px = true,
            py = false,
            pz = true,
            rx = false,
            ry = true,
            rz = false,
        )
        assertTrue(bound.depthOrder)
        assertNotNull(bound.layer(1L)!!.cameraOrbit())

        val storedCam = bound.layer(1L)!!
        assertEquals(0f, storedCam.location[0], 0.01f)
        assertEquals(0f, storedCam.location[1], 0.01f)
        assertEquals(600f, storedCam.location[2], 0.01f)
        assertEquals(0f, storedCam.tilt[0], 0.01f)
        assertEquals(0f, storedCam.tilt[1], 0.01f)

        val (bindPos, bindRot) = bound.orbitEffectiveCamera(storedCam, 0)
        assertEquals(360f, bindPos[0], 0.01f)
        assertEquals(360f, bindPos[1], 0.01f)
        assertEquals(-600f, bindPos[2], 0.01f)
        assertEquals(0f, bindRot[0], 0.01f)
        assertEquals(0f, bindRot[1], 0.01f)
        assertEquals(0f, bindRot[2], 0.01f)

        val az90 = bound.update(1L) { l -> l.withTransform("location", 90f, 0f, 600f) }
        val (p90, r90) = az90.orbitEffectiveCamera(az90.layer(1L)!!, 0)
        assertEquals(960f, p90[0], 0.05f)
        assertEquals(360f, p90[1], 0.05f)
        assertEquals(0f, p90[2], 0.05f)
        assertEquals(90f, r90[1], 0.05f)

        val az180 = bound.update(1L) { l -> l.withTransform("location", 180f, 0f, 600f) }
        val (p180, r180) = az180.orbitEffectiveCamera(az180.layer(1L)!!, 0)
        assertEquals(360f, p180[0], 0.05f)
        assertEquals(360f, p180[1], 0.05f)
        assertEquals(600f, p180[2], 0.05f)
        assertEquals(180f, r180[1], 0.05f)

        val az360 = bound.update(1L) { l -> l.withTransform("location", 360f, 0f, 600f) }
        val (p360, r360) = az360.orbitEffectiveCamera(az360.layer(1L)!!, 0)
        assertEquals(360f, p360[0], 0.05f)
        assertEquals(360f, p360[1], 0.05f)
        assertEquals(-600f, p360[2], 0.05f)
        assertEquals(360f, r360[1], 0.05f)

        val el45 = bound.update(1L) { l -> l.withTransform("location", 0f, 45f, 600f) }
        val (pEl45, rEl45) = el45.orbitEffectiveCamera(el45.layer(1L)!!, 0)
        val elRad = Math.toRadians(45.0)
        assertEquals(360f, pEl45[0], 0.05f)
        assertEquals((360.0 - 600.0 * sin(elRad)).toFloat(), pEl45[1], 0.05f)
        assertEquals((-600.0 * cos(elRad)).toFloat(), pEl45[2], 0.05f)
        assertEquals(45f, rEl45[0], 0.05f)

        val dist1200 = bound.update(1L) { l -> l.withTransform("location", 0f, 0f, 1200f) }
        val (pD1200, _) = dist1200.orbitEffectiveCamera(dist1200.layer(1L)!!, 0)
        assertEquals(360f, pD1200[0], 0.05f)
        assertEquals(360f, pD1200[1], 0.05f)
        assertEquals(-1200f, pD1200[2], 0.05f)

        val movedTarget = bound.update(2L) { l ->
            l.withTransform("location", 460f, 500f, 100f).withTilt(0f, 90f)
        }
        val (pT90, rT90) = movedTarget.orbitEffectiveCamera(movedTarget.layer(1L)!!, 0)
        assertEquals(1060f, pT90[0], 0.05f)
        assertEquals(360f, pT90[1], 0.05f)
        assertEquals(100f, pT90[2], 0.05f)
        assertEquals(90f, rT90[1], 0.05f)

        val unbound = movedTarget.applyCameraOrbit(
            cameraId = 1L,
            timeMs = 0,
            enabled = false,
            targetId = 2L,
            px = true,
            py = false,
            pz = true,
            rx = false,
            ry = true,
            rz = false,
        )
        val camAfter = unbound.layer(1L)!!
        assertNull(camAfter.cameraOrbit())
        assertEquals(1060f, camAfter.location[0], 0.05f)
        assertEquals(360f, camAfter.location[1], 0.05f)
        assertEquals(100f, camAfter.location[2], 0.05f)
        assertEquals(90f, camAfter.tilt[1], 0.05f)
    }

    @Test
    fun reparentingShapeToOrbitCameraKeepsWorldPosition() {
        val target = XmlNode(
            "shape",
            linkedMapOf("id" to "10", "label" to "Target", "startTime" to "0", "endTime" to "4000", "s" to ".rect"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to "960,540,0"))))),
        )
        val cam = XmlNode(
            "camera",
            linkedMapOf("id" to "11", "label" to "Kamera 1", "startTime" to "0", "endTime" to "4000"),
            listOf(
                XmlNode("transform", children = listOf(
                    XmlNode("locationX", linkedMapOf("value" to "45")),
                    XmlNode("locationY", linkedMapOf("value" to "-10")),
                    XmlNode("locationZ", linkedMapOf("value" to "2977.5476")),
                )),
                XmlNode("fov", linkedMapOf("value" to "60")),
            ),
        )
        val child = XmlNode(
            "shape",
            linkedMapOf("id" to "12", "label" to "Child", "startTime" to "0", "endTime" to "4000", "s" to ".roundrect"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to "960,540,-2176.86"))))),
        )
        val scene = Scene(XmlNode("scene", linkedMapOf("width" to "1920", "height" to "1080", "fps" to "60", "totalTime" to "4000"), listOf(target, cam, child)))
            .applyCameraOrbit(11L, 0, true, 10L, true, true, true, false, false, false)
            .update(11L) {
                it.withLocationAxis(0, 45f).withLocationAxis(1, -10f).withLocationAxis(2, 2977.5476f)
            }
        val before = scene.place(scene.layer(12L)!!, 0)
        val reparented = scene.rebased(scene.layer(12L)!!, 11L, 0)!!
        val updated = scene.update(12L) { reparented }
        val after = updated.place(updated.layer(12L)!!, 0)
        assertEquals(before.x, after.x, 0.5f)
        assertEquals(before.y, after.y, 0.5f)
        assertEquals(before.z, after.z, 0.5f)
        assertTrue("Child local Z should stay near camera offset, not -5154: ${reparented.location[2]}", reparented.location[2] > 0f)
    }

    @Test
    fun reparentingShapeToLookAtCameraKeepsWorldPosition() {
        val target = XmlNode(
            "shape",
            linkedMapOf("id" to "20", "label" to "Target", "startTime" to "0", "endTime" to "4000", "s" to ".rect"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to "960,540,0"))))),
        )
        val cam = XmlNode(
            "camera",
            linkedMapOf("id" to "21", "label" to "Kamera 1", "startTime" to "0", "endTime" to "4000"),
            listOf(
                XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to "1960,540,-1000")))),
                XmlNode("fov", linkedMapOf("value" to "60")),
            ),
        )
        val child = XmlNode(
            "shape",
            linkedMapOf("id" to "22", "label" to "Child", "startTime" to "0", "endTime" to "4000", "s" to ".rect"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to "960,540,-200"))))),
        )
        val scene = Scene(XmlNode("scene", linkedMapOf("width" to "1920", "height" to "1080", "fps" to "60", "totalTime" to "4000"), listOf(target, cam, child)))
            .withDepthOrder(true)
            .update(21L) { it.withCameraLookAt(20L) }
        val before = scene.place(scene.layer(22L)!!, 0)
        val reparented = scene.rebased(scene.layer(22L)!!, 21L, 0)!!
        val updated = scene.update(22L) { reparented }
        val after = updated.place(updated.layer(22L)!!, 0)
        assertEquals(before.x, after.x, 0.5f)
        assertEquals(before.y, after.y, 0.5f)
        assertEquals(before.z, after.z, 0.5f)
    }
}
