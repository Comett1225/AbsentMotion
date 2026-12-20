package app.absentmotion.model

import app.absentmotion.editor.place
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

data class CameraOrbitConfig(
    val targetId: Long,
    val px: Boolean = true,
    val py: Boolean = true,
    val pz: Boolean = true,
    val rx: Boolean = false,
    val ry: Boolean = false,
    val rz: Boolean = false,
    val anchorPos: FloatArray = floatArrayOf(0f, 0f, 0f),
    val anchorRot: FloatArray = floatArrayOf(0f, 0f, 0f),
)

private fun orbitSpin(axis: Int, degrees: Double): DoubleArray {
    val r = Math.toRadians(degrees)
    val c = cos(r)
    val s = sin(r)
    return when (axis) {
        0 -> doubleArrayOf(1.0, 0.0, 0.0, 0.0, c, -s, 0.0, s, c)
        1 -> doubleArrayOf(c, 0.0, s, 0.0, 1.0, 0.0, -s, 0.0, c)
        else -> doubleArrayOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0)
    }
}

private fun orbitMul(a: DoubleArray, b: DoubleArray) =
    DoubleArray(9) { i -> (0..2).sumOf { k -> a[i / 3 * 3 + k] * b[k * 3 + i % 3] } }

private fun DoubleArray.orbitOn(x: Double, y: Double, z: Double) =
    DoubleArray(3) { i -> this[3 * i] * x + this[3 * i + 1] * y + this[3 * i + 2] * z }

fun cameraBasis(tiltX: Float, tiltY: Float, rawRotZ: Float): DoubleArray =
    orbitMul(orbitMul(orbitSpin(1, -tiltY.toDouble()), orbitSpin(0, -tiltX.toDouble())), orbitSpin(2, rawRotZ.toDouble()))

fun layerBasis(tiltX: Float, tiltY: Float, rawRotZ: Float): DoubleArray =
    orbitMul(orbitSpin(2, rawRotZ.toDouble()), orbitMul(orbitSpin(1, -tiltY.toDouble()), orbitSpin(0, -tiltX.toDouble())))

fun localMoveStep(
    isCamera: Boolean,
    tiltX: Float,
    tiltY: Float,
    rawRotZ: Float,
    dx: Float,
    dy: Float,
    dz: Float,
): FloatArray {
    val basis = if (isCamera) cameraBasis(tiltX, tiltY, rawRotZ) else layerBasis(tiltX, tiltY, rawRotZ)
    val out = basis.orbitOn(dx.toDouble(), dy.toDouble(), dz.toDouble())
    return floatArrayOf(out[0].toFloat(), out[1].toFloat(), out[2].toFloat())
}

private fun cartesianToOrbit(camPos: FloatArray, targetPos: FloatArray): FloatArray {
    val dx = (camPos[0] - targetPos[0]).toDouble()
    val dy = (camPos[1] - targetPos[1]).toDouble()
    val dz = (camPos[2] - targetPos[2]).toDouble()
    val horiz = hypot(dx, dz)
    val dist = max(1.0, hypot(horiz, dy)).toFloat()
    val az = Math.toDegrees(atan2(dx, -dz)).toFloat()
    val el = Math.toDegrees(atan2(-dy, horiz)).toFloat()
    return floatArrayOf(az, el, dist)
}

private fun Layer.withFreshTransform(name: String, vararg values: Float): Layer =
    withElement(PropRef(PropRef.Kind.Transform, name), XmlNode(name, linkedMapOf("value" to formatFloats(values))))

fun Layer.cameraOrbit(): CameraOrbitConfig? {
    val child = node.child("orbit") ?: return null
    val targetId = child["target"]?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    return CameraOrbitConfig(
        targetId = targetId,
        px = child["px"] != "0",
        py = child["py"] != "0",
        pz = child["pz"] != "0",
        rx = child["rx"] == "1",
        ry = child["ry"] == "1",
        rz = child["rz"] == "1",
        anchorPos = floats(child["anchorPos"], floatArrayOf(0f, 0f, 0f)),
        anchorRot = floats(child["anchorRot"], floatArrayOf(0f, 0f, 0f)),
    )
}

fun Layer.withCameraOrbit(config: CameraOrbitConfig?): Layer {
    if (config == null) return copy(node = node.withChild("orbit", null))
    val attrs = linkedMapOf(
        "target" to config.targetId.toString(),
        "px" to if (config.px) "1" else "0",
        "py" to if (config.py) "1" else "0",
        "pz" to if (config.pz) "1" else "0",
        "rx" to if (config.rx) "1" else "0",
        "ry" to if (config.ry) "1" else "0",
        "rz" to if (config.rz) "1" else "0",
        "anchorPos" to formatFloats(config.anchorPos),
        "anchorRot" to formatFloats(config.anchorRot),
    )
    return copy(node = node.withChild("orbit", XmlNode("orbit", attrs)))
}

fun Layer.cameraLookAt(): Long? = node.child("lookAt")?.get("target")?.toLongOrNull()?.takeIf { it > 0L }

fun Layer.withCameraLookAt(targetId: Long?): Layer =
    copy(node = node.withChild("lookAt", targetId?.takeIf { it > 0L }?.let { XmlNode("lookAt", linkedMapOf("target" to it.toString())) }))

fun Scene.orbitTargets(cameraId: Long): List<Layer> =
    layers.filter { it.id != cameraId && it.kind != "camera" && it.kind != "audio" }

fun Scene.effectiveEuler(layer: Layer, timeMs: Int, depth: Int = 0): FloatArray {
    val at = layer.at(timeMs, fps)
    val tilt = at.tilt
    val rotZ = at.transform("rotation", 0f)[0]
    if (depth >= 16) return floatArrayOf(tilt[0], tilt[1], rotZ)
    val parent = layer.node["parent"]?.toLongOrNull()?.takeIf { it != layer.id }?.let { id -> layers.firstOrNull { it.id == id } }
        ?: return floatArrayOf(tilt[0], tilt[1], rotZ)
    val pe = effectiveEuler(parent, timeMs, depth + 1)
    return floatArrayOf(tilt[0] + pe[0], tilt[1] + pe[1], rotZ + pe[2])
}

fun Scene.orbitEffectiveCamera(camera: Layer, timeMs: Int): Pair<FloatArray, FloatArray> {
    val at = camera.at(timeMs, fps)
    val loc = at.location
    val tilt = at.tilt
    val rotZ = at.transform("rotation", 0f)[0]
    val ownPos = floatArrayOf(loc[0], loc[1], loc[2])
    val ownEuler = floatArrayOf(tilt[0], tilt[1], rotZ)
    val orb = camera.cameraOrbit()
    if (orb == null) {
        val lookTargetId = camera.cameraLookAt() ?: return ownPos to ownEuler
        val target = layer(lookTargetId)?.takeIf { it.id != camera.id } ?: return ownPos to ownEuler
        val tp = place(target, timeMs)
        val vx = tp.x - ownPos[0]
        val vy = tp.y - ownPos[1]
        val vz = tp.z - ownPos[2]
        val horiz = hypot(vx.toDouble(), vz.toDouble())
        if (hypot(horiz, vy.toDouble()) > 1e-4) {
            val lookTy = Math.toDegrees(atan2(-vx.toDouble(), vz.toDouble())).toFloat()
            val lookTx = Math.toDegrees(atan2(vy.toDouble(), horiz)).toFloat()
            return ownPos to floatArrayOf(lookTx + tilt[0], lookTy + tilt[1], rotZ)
        }
        return ownPos to ownEuler
    }
    val target = layer(orb.targetId)?.takeIf { it.id != camera.id } ?: return ownPos to ownEuler
    val tp = place(target, timeMs)
    val te = effectiveEuler(target, timeMs)
    val tx = if (orb.px) tp.x else orb.anchorPos[0]
    val ty = if (orb.py) tp.y else orb.anchorPos[1]
    val tz = if (orb.pz) tp.z else orb.anchorPos[2]
    val drx = if (orb.rx) te[0] - orb.anchorRot[0] else 0f
    val dry = if (orb.ry) te[1] - orb.anchorRot[1] else 0f
    val drz = if (orb.rz) te[2] - orb.anchorRot[2] else 0f
    val az = loc[0] + dry
    val el = loc[1] + drx
    val dist = max(1f, abs(loc[2]))
    val azRad = Math.toRadians(az.toDouble())
    val elRad = Math.toRadians(el.toDouble())
    val ce = cos(elRad)
    val effPos = floatArrayOf(
        (tx + dist * ce * sin(azRad)).toFloat(),
        (ty - dist * sin(elRad)).toFloat(),
        (tz - dist * ce * cos(azRad)).toFloat(),
    )
    val effEuler = floatArrayOf(el + tilt[0], az + tilt[1], rotZ + drz)
    return effPos to effEuler
}

fun Scene.applyCameraOrbit(
    cameraId: Long,
    timeMs: Int,
    enabled: Boolean,
    targetId: Long?,
    px: Boolean,
    py: Boolean,
    pz: Boolean,
    rx: Boolean,
    ry: Boolean,
    rz: Boolean,
): Scene {
    val camera = layer(cameraId)?.takeIf { it.kind == "camera" } ?: return this
    val existing = camera.cameraOrbit()
    val hadOrbit = existing != null
    val (effPos, effEuler) = orbitEffectiveCamera(camera, timeMs)
    if (!enabled || targetId == null) {
        return update(cameraId) { l ->
            val next = if (hadOrbit) {
                l.withFreshTransform("location", effPos[0], effPos[1], effPos[2])
                    .withFreshTransform("tilt", effEuler[0], effEuler[1])
                    .withFreshTransform("rotation", effEuler[2])
            } else {
                l
            }
            next.withCameraOrbit(null)
        }
    }
    val target = layer(targetId)?.takeIf { it.id != cameraId } ?: return this
    val tp = place(target, timeMs)
    val te = effectiveEuler(target, timeMs)
    val config = CameraOrbitConfig(
        targetId = targetId,
        px = px,
        py = py,
        pz = pz,
        rx = rx,
        ry = ry,
        rz = rz,
        anchorPos = floatArrayOf(tp.x, tp.y, tp.z),
        anchorRot = floatArrayOf(te[0], te[1], te[2]),
    )
    val withDepth = if (!depthOrder) withDepthOrder(true) else this
    return withDepth.update(cameraId) { l ->
        val unparented = l.copy(node = l.node.with("parent", null))
        val keepKeys = existing != null && existing.targetId == targetId &&
            unparented.element(PropRef.Location)?.isKeyframed == true
        val prepared = if (keepKeys) {
            unparented
        } else {
            val sph = cartesianToOrbit(effPos, config.anchorPos)
            val offTx = if (hadOrbit) effEuler[0] - sph[1] else 0f
            val offTy = if (hadOrbit) effEuler[1] - sph[0] else 0f
            val offRz = if (hadOrbit) effEuler[2] else 0f
            if (existing == null || existing.targetId != targetId) {
                unparented.withFreshTransform("location", sph[0], sph[1], sph[2])
                    .withFreshTransform("tilt", offTx, offTy)
                    .withFreshTransform("rotation", offRz)
            } else {
                unparented.at(timeMs, fps)
                    .withTransform("location", sph[0], sph[1], sph[2])
                    .withTilt(offTx, offTy)
                    .withTransform("rotation", offRz)
            }
        }
        prepared.withCameraOrbit(config).withCameraLookAt(null)
    }
}

fun Scene.applyCameraLookAt(cameraId: Long, timeMs: Int, targetId: Long?): Scene {
    val camera = layer(cameraId)?.takeIf { it.kind == "camera" } ?: return this
    val hadOrbit = camera.cameraOrbit() != null
    val hadLookAt = camera.cameraLookAt() != null
    val (effPos, effEuler) = orbitEffectiveCamera(camera, timeMs)
    if (targetId == null) {
        return update(cameraId) { l ->
            val next = if (hadLookAt) {
                l.withFreshTransform("tilt", effEuler[0], effEuler[1])
            } else {
                l
            }
            next.withCameraLookAt(null)
        }
    }
    layer(targetId)?.takeIf { it.id != cameraId } ?: return this
    val withDepth = if (!depthOrder) withDepthOrder(true) else this
    return withDepth.update(cameraId) { l ->
        val base = if (hadOrbit) {
            l.withFreshTransform("location", effPos[0], effPos[1], effPos[2])
                .withFreshTransform("rotation", effEuler[2])
                .withCameraOrbit(null)
        } else {
            l
        }
        base.withFreshTransform("tilt", 0f, 0f).withCameraLookAt(targetId)
    }
}
