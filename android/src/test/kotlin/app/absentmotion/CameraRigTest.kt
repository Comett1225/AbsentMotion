package app.absentmotion

import app.absentmotion.model.CameraFov
import app.absentmotion.model.CameraMove
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.cameraFov
import app.absentmotion.model.cameraFovOf
import app.absentmotion.model.cameraFrame
import app.absentmotion.model.cameraMoveSpan
import app.absentmotion.model.cameraZoomOf
import app.absentmotion.model.defaultCameraId
import app.absentmotion.model.formatFloats
import app.absentmotion.model.keyframes
import app.absentmotion.model.withCameraFrameScaled
import app.absentmotion.model.withCameraMove
import app.absentmotion.editor.cameraDragged
import app.absentmotion.editor.place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class CameraRigTest {
    private val distance = 623.5383f

    private fun camera(id: Long, start: Int = 0, end: Int = 4000, hidden: Boolean = false) = XmlNode(
        "camera",
        linkedMapOf("id" to "$id", "label" to "Camera $id", "startTime" to "$start", "endTime" to "$end").apply { if (hidden) put("hidden", "true") },
        listOf(
            XmlNode("transform", children = listOf(XmlNode("location", linkedMapOf("value" to formatFloats(floatArrayOf(360f, 360f, -distance)))))),
            XmlNode("fov", linkedMapOf("value" to formatFloats(floatArrayOf(60f)))),
        ),
    )

    private fun shape(id: Long) = XmlNode("shape", linkedMapOf("id" to "$id", "startTime" to "0", "endTime" to "4000", "s" to ".circle"))

    private fun scene(vararg layers: XmlNode) =
        Scene(XmlNode("scene", linkedMapOf("width" to "720", "height" to "720", "fps" to "30", "totalTime" to "4000"), layers.toList()))

    private fun Scene.cam(id: Long): Layer = layer(id)!!

    private fun Layer.keys(ref: PropRef) = element(ref)?.keyframes.orEmpty()

    private fun values(text: String) = text.split(',').map { it.toFloat() }

    @Test
    fun zoomAndAngleAreTheSameSetting() {
        assertEquals(623.54f, cameraZoomOf(60f, 720), 0.01f)
        assertEquals(60f, cameraFovOf(cameraZoomOf(60f, 720), 720), 0.001f)
        assertEquals(720f, Layer(camera(1)).cameraFrame(720, 720).first, 0.1f)
    }

    @Test
    fun pinchScalesTheFrameAndKeepsThePlace() {
        val s = scene(camera(1))
        val wider = s.cameraDragged(s.cam(1), 0, 0f, 0f, 2f, false)
        assertEquals(1440f, wider.cameraFrame(720, 720).first, 0.5f)
        assertEquals(-distance, wider.location[2], 0.001f)
        assertEquals(360f, wider.location[0], 0.001f)
        val moved = s.cameraDragged(s.cam(1), 0, 10f, -20f, 1f, false)
        assertEquals(370f, moved.location[0], 0.001f)
        assertEquals(340f, moved.location[1], 0.001f)
        assertEquals(60f, moved.cameraFov, 0.001f)
        assertEquals(179.9f, Layer(camera(1)).withCameraFrameScaled(1e6f).cameraFov, 0.001f)
    }

    @Test
    fun aParentedCameraFollowsTheDragInTheWorld() {
        val parent = XmlNode("nullobj", linkedMapOf("id" to "5", "startTime" to "0", "endTime" to "4000"), listOf(XmlNode("transform", children = listOf(
            XmlNode("location", linkedMapOf("value" to "360,360,0")), XmlNode("rotation", linkedMapOf("value" to "90")), XmlNode("scale", linkedMapOf("value" to "2,2")),
        ))))
        val child = camera(2).let { it.copy(attrs = LinkedHashMap(it.attrs).apply { put("parent", "5") }) }
        val s = scene(parent, child)
        val before = s.place(s.cam(2), 0)
        val moved = s.update(2) { s.cameraDragged(it, 0, 100f, 0f, 1f, false) }
        val after = moved.place(moved.cam(2), 0)
        assertEquals(before.x + 100f, after.x, 0.01f)
        assertEquals(before.y, after.y, 0.01f)
    }

    @Test
    fun throughTheLensTheDragMovesThePictureWithTheFingerAndPinchZoomsIn() {
        val s = scene(camera(1))
        val dragged = s.cameraDragged(s.cam(1), 0, 100f, 0f, 1f, true)
        assertEquals(260f, dragged.location[0], 0.01f)
        assertEquals(360f, dragged.location[1], 0.01f)
        val turned = scene(camera(1)).update(1) { it.withTransform("rotation", 90f) }
        val sideways = turned.cameraDragged(turned.cam(1), 0, 100f, 0f, 1f, true)
        assertEquals(360f, sideways.location[0], 0.01f)
        assertEquals(260f, sideways.location[1], 0.01f)
        assertEquals(360f, s.cameraDragged(s.cam(1), 0, 0f, 0f, 2f, true).cameraFrame(720, 720).first, 0.5f)
    }

    @Test
    fun theLowestVisibleCameraIsTheDefault() {
        assertEquals(2L, scene(shape(1), camera(2), camera(3)).defaultCameraId)
        assertEquals(3L, scene(camera(2, hidden = true), camera(3)).defaultCameraId)
        assertNull(scene(shape(1)).defaultCameraId)
    }

    @Test
    fun pushInWritesTwoEasedKeysForwardOnly() {
        val s = scene(shape(1), camera(2)).withCameraMove(2, CameraMove.PushIn, 1000, 2000)
        val keys = s.cam(2).keys(PropRef.Location)
        assertEquals(2, keys.size)
        assertEquals(0.25f, keys[0].t, 1e-4f)
        assertEquals(0.75f, keys[1].t, 1e-4f)
        assertEquals(-distance, values(keys[0].v)[2], 0.01f)
        assertEquals(-distance * 0.65f, values(keys[1].v)[2], 0.01f)
        assertNotNull(keys[1].e)
        assertTrue(s.cam(2).keys(PropRef.Rotation).isEmpty())
        assertTrue(s.cam(2).keys(CameraFov).isEmpty())
    }

    @Test
    fun dollyZoomKeepsTheFrameAtTheSubjectTheSameSize() {
        val c = scene(camera(2)).withCameraMove(2, CameraMove.DollyZoom, 0, 4000).cam(2)
        val z = c.keys(PropRef.Location).map { values(it.v)[2] }
        val fov = c.keys(CameraFov).map { it.v.toFloat() }
        assertEquals(9, z.size)
        assertEquals(z.size, fov.size)
        val start = -z[0] * tan(Math.toRadians(fov[0] / 2.0)).toFloat()
        for (i in z.indices) assertEquals(start, -z[i] * tan(Math.toRadians(fov[i] / 2.0)).toFloat(), 0.5f)
        assertEquals(-distance / 2, z.last(), 0.01f)
    }

    @Test
    fun orbitAndHandheldComeBackToWhereTheyStarted() {
        for (move in listOf(CameraMove.Orbit, CameraMove.Handheld)) {
            val keys = scene(camera(2)).withCameraMove(2, move, 0, 2000).cam(2).keys(PropRef.Location)
            assertTrue(keys.size > 4)
            assertEquals(keys.first().v, keys.last().v)
        }
        val shaky = scene(camera(2)).withCameraMove(2, CameraMove.Handheld, 0, 2000)
        assertEquals(shaky, scene(camera(2)).withCameraMove(2, CameraMove.Handheld, 0, 2000))
        assertTrue(shaky.cam(2).keys(PropRef.Rotation).isNotEmpty())
    }

    @Test
    fun depthOrbitTurnsTowardTheSubject() {
        val old = scene(camera(2)).withCameraMove(2, CameraMove.Orbit, 0, 2000).cam(2)
        val orbit = scene(camera(2)).withDepthOrder(true).withCameraMove(2, CameraMove.Orbit, 0, 2000).cam(2)
        assertTrue(old.keys(PropRef.Tilt).isEmpty())
        val tilt = orbit.keys(PropRef.Tilt)
        val positions = orbit.keys(PropRef.Location)
        assertEquals(17, tilt.size)
        assertEquals(positions.first().v, positions.last().v)
        assertTrue(tilt.any { kotlin.math.abs(values(it.v)[1]) > 1f })
        assertTrue(positions.any { kotlin.math.abs(values(it.v)[2] + distance) > 1f })
    }

    @Test
    fun depthOrbitOfATurnedCameraKeepsLookingAtTheSamePoint() {
        fun facing(turn: Float, tiltX: Float, tiltY: Float): List<Double> {
            val r = Math.toRadians(turn.toDouble()); val tx = Math.toRadians(tiltX.toDouble()); val ty = Math.toRadians(tiltY.toDouble())
            val fx = -kotlin.math.cos(tx) * kotlin.math.sin(ty); val fy = kotlin.math.sin(tx)
            return listOf(fx * kotlin.math.cos(r) - fy * kotlin.math.sin(r), fx * kotlin.math.sin(r) + fy * kotlin.math.cos(r), kotlin.math.cos(tx) * kotlin.math.cos(ty))
        }
        val start = scene(camera(2)).withDepthOrder(true).update(2) { it.withTransform("rotation", 90f).withTransform("tilt", 10f, 0f) }
        val orbit = start.withCameraMove(2, CameraMove.Orbit, 0, 2000).cam(2)
        val positions = orbit.keys(PropRef.Location).map { values(it.v) }
        val tilts = orbit.keys(PropRef.Tilt).map { values(it.v) }
        assertEquals(positions.size, tilts.size)
        val looks = positions.indices.map { i -> val f = facing(90f, tilts[i][0], tilts[i][1]); List(3) { positions[i][it] + distance * f[it] } }
        for (look in looks) for (axis in 0..2) assertEquals(looks[0][axis], look[axis], 0.05)
        assertTrue(tilts.any { kotlin.math.abs(it[1]) > 1f })
    }

    @Test
    fun anotherMoveReplacesTheLastOne() {
        val first = scene(camera(2)).withCameraMove(2, CameraMove.PushIn, 0, 3000)
        val second = first.withCameraMove(2, CameraMove.Pan, 0, 1000, clearToMs = 3000)
        val keys = second.cam(2).keys(PropRef.Location)
        assertEquals(2, keys.size)
        assertEquals(0.25f, keys.last().t, 1e-4f)
        assertEquals(-distance, values(keys.last().v)[2], 0.01f)
        assertEquals(720f, values(keys.last().v)[0], 0.5f)
    }

    @Test
    fun movesStayInsideTheCameraClip() {
        val s = scene(camera(2, start = 1000, end = 2000))
        assertEquals(1000 to 2000, s.cameraMoveSpan(2, 0, 5000))
        assertEquals(1500 to 2000, s.cameraMoveSpan(2, 1500, 3000))
        assertNull(s.cameraMoveSpan(9, 0, 1000))
    }
}
