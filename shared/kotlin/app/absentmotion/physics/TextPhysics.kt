package app.absentmotion.physics

import org.dyn4j.collision.CategoryFilter
import org.dyn4j.collision.manifold.Manifold
import org.dyn4j.dynamics.Body
import org.dyn4j.dynamics.BodyFixture
import org.dyn4j.dynamics.ContinuousDetectionMode
import org.dyn4j.geometry.Geometry
import org.dyn4j.geometry.MassType
import org.dyn4j.geometry.Polygon
import org.dyn4j.geometry.Vector2
import org.dyn4j.world.ManifoldCollisionData
import org.dyn4j.world.World
import org.dyn4j.world.listener.CollisionListenerAdapter
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

internal data class TextGlyphBox(
    val index: Int,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = (right - left).coerceAtLeast(1.0)
    val height: Double get() = (bottom - top).coerceAtLeast(1.0)
    val centerX: Double get() = (left + right) * 0.5
    val centerY: Double get() = (top + bottom) * 0.5
}

internal data class Affine2D(
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val tx: Double,
    val ty: Double,
) {
    fun mapX(x: Double, y: Double): Double = a * x + c * y + tx
    fun mapY(x: Double, y: Double): Double = b * x + d * y + ty

    fun scaleX(): Double = hypot(a, b).coerceAtLeast(1e-4)
    fun scaleY(): Double = hypot(c, d).coerceAtLeast(1e-4)
    fun rotationDeg(): Double = Math.toDegrees(atan2(b, a))

    fun inverse(): Affine2D {
        val det = a * d - b * c
        if (!det.isFinite() || abs(det) < 1e-9) return Identity
        val inv = 1.0 / det
        return Affine2D(
            d * inv,
            -b * inv,
            -c * inv,
            a * inv,
            (c * ty - d * tx) * inv,
            (b * tx - a * ty) * inv,
        )
    }

    companion object {
        val Identity = Affine2D(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        fun fromSkMatrix(m: FloatArray?): Affine2D {
            if (m == null || m.size < 9) return Identity
            if (abs(m[6]) > 1e-5f || abs(m[7]) > 1e-5f) return Identity
            val values = DoubleArray(6) { i ->
                when (i) {
                    0 -> m[0].toDouble()
                    1 -> m[3].toDouble()
                    2 -> m[1].toDouble()
                    3 -> m[4].toDouble()
                    4 -> m[2].toDouble()
                    else -> m[5].toDouble()
                }
            }
            if (values.any { !it.isFinite() }) return Identity
            return Affine2D(values[0], values[1], values[2], values[3], values[4], values[5])
        }

        fun fromPlace(x: Double, y: Double, px: Double, py: Double, sx: Double, sy: Double, rotDeg: Double): Affine2D {
            val r = Math.toRadians(rotDeg)
            val cs = cos(r)
            val sn = sin(r)
            val a = cs * sx
            val b = sn * sx
            val c = -sn * sy
            val d = cs * sy
            val tx = x - (a * px + c * py)
            val ty = y - (b * px + d * py)
            return Affine2D(a, b, c, d, tx, ty)
        }
    }
}

internal enum class PhysicsShape { Box, Circle, Mesh }

internal data class PhysicsPose(val x: Double, val y: Double, val angle: Double)

internal data class PhysicsBody(
    val id: Long,
    val shape: PhysicsShape,
    val width: Double,
    val height: Double,
    val x: Double,
    val y: Double,
    val angle: Double,
    val first: Int,
    val last: Int,
    val fixed: Boolean,
    val mesh: PhysicsMesh? = null,
    val source: ((Double) -> PhysicsPose)? = null,
)

internal sealed interface TextPhysicsCollider {
    data class Floor(val y: Double) : TextPhysicsCollider
    data class ScreenEdges(val width: Double, val height: Double) : TextPhysicsCollider
    data class BodyShape(
        val body: PhysicsBody,
        val poseAt: ((Double) -> PhysicsPose)? = null,
    ) : TextPhysicsCollider
}

internal data class TextPhysicsExtraCollider(
    val body: PhysicsBody,
    val poseAt: ((Double) -> PhysicsPose)? = null,
    val startMs: Double = Double.NEGATIVE_INFINITY,
    val endMs: Double = Double.POSITIVE_INFINITY,
)

internal data class TextPhysicsParams(
    val startMs: Double,
    val gravity: Double = 9.8,
    val gravityAngleDeg: Double = 90.0,
    val floorY: Double = 900.0,
    val solidUntilImpact: Boolean = true,
    val shatterForce: Double = 2.5,
    val bounce: Double = 0.45,
    val spin: Double = 1.0,
    val friction: Double = 0.5,
    val fadeAfterImpact: Boolean = false,
    val fadeDelaySec: Double = 0.3,
    val fadeDurationSec: Double = 0.6,
    val seed: Int = 1,
    val pixelsPerMetre: Double = 100.0,
    val fixedStepSec: Double = 1.0 / 120.0,
)

private class DeterministicRng(seed: Long) {
    private var state = seed xor 0x9E3779B97F4A7C15UL.toLong()

    fun nextUnit(): Double {
        state += 0x9E3779B97F4A7C15UL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        z = z xor (z ushr 31)
        return ((z ushr 11) and ((1L shl 53) - 1)).toDouble() / (1L shl 53).toDouble()
    }

    fun nextSigned(): Double = nextUnit() * 2.0 - 1.0
}

private data class LetterKick(
    val index: Int,
    val pointX: Double,
    val pointY: Double,
    val normalX: Double,
    val normalY: Double,
)

private class ExtraColliderState(
    val spec: TextPhysicsExtraCollider,
    val body: Body,
    var active: Boolean,
    var lastPose: PhysicsPose?,
)

internal class TextPhysicsSimulation(
    glyphs: List<TextGlyphBox>,
    private val startTransform: Affine2D,
    val params: TextPhysicsParams,
    private val collider: TextPhysicsCollider,
    private val extraColliders: List<TextPhysicsExtraCollider> = emptyList(),
) {
    private val activeGlyphs = glyphs.take(MaxLetters)
    private val maxGlyphIndex = activeGlyphs.maxOfOrNull { it.index } ?: -1
    private val count = activeGlyphs.size
    private val ppm = params.pixelsPerMetre.coerceAtLeast(10.0)
    private val dt = params.fixedStepSec.coerceIn(1.0 / 240.0, 1.0 / 30.0)
    private val restitution = params.bounce.coerceIn(0.0, 1.0)
    private val friction = params.friction.coerceIn(0.0, 4.0)
    private val world = World<Body>()
    private val colliderBody = Body()
    private val colliderBodies = HashSet<Body>()
    private val extraStates = ArrayList<ExtraColliderState>()
    private val letterWorldStarts = ArrayList<Vector2>(count)
    private val letterWorldSizes = ArrayList<Pair<Double, Double>>(count)
    private val startAngleRad = Math.toRadians(startTransform.rotationDeg())
    private val letterBodies = arrayOfNulls<Body>(count)
    private val letterAngles = DoubleArray(count) { startTransform.rotationDeg() }
    private val impactTimes = DoubleArray(count) { -1.0 }
    private val bodyToIndex = HashMap<Body, Int>()
    private var solidBody: Body? = null
    private var solidAngleDeg = 0.0
    private var shattered = false
    private var pendingShatter: LetterKick? = null
    private val pendingKicks = ArrayList<LetterKick>()
    private var stepIndex = 0
    private val snapshots = ArrayList<FloatArray>()
    private var lastColliderPose: PhysicsPose? = null
    private val colliderDynamic = (collider as? TextPhysicsCollider.BodyShape)?.poseAt != null
    private val maxCachedSteps = MaxCachedSteps
    private var worldCenterX = 0.0
    private var worldCenterY = 0.0

    init {
        val gRad = Math.toRadians(params.gravityAngleDeg)
        world.setGravity(params.gravity * cos(gRad), params.gravity * sin(gRad))
        world.settings.continuousDetectionMode = ContinuousDetectionMode.ALL
        world.settings.velocityConstraintSolverIterations = 8
        world.settings.positionConstraintSolverIterations = 4

        val sx = startTransform.scaleX()
        val sy = startTransform.scaleY()
        var sumX = 0.0
        var sumY = 0.0
        for (glyph in activeGlyphs) {
            val wx = startTransform.mapX(glyph.centerX, glyph.centerY) / ppm
            val wy = startTransform.mapY(glyph.centerX, glyph.centerY) / ppm
            val w = (glyph.width * sx).coerceAtLeast(2.0) / ppm
            val h = (glyph.height * sy).coerceAtLeast(2.0) / ppm
            letterWorldStarts.add(Vector2(wx, wy))
            letterWorldSizes.add(w to h)
            sumX += wx
            sumY += wy
        }
        if (count > 0) {
            worldCenterX = sumX / count
            worldCenterY = sumY / count
        }

        setupCollider()
        setupExtraColliders()

        if (count > 0) {
            if (params.solidUntilImpact) setupSolidBody() else spawnLetterBodies(emptyList())
        }

        world.addCollisionListener(object : CollisionListenerAdapter<Body, BodyFixture>() {
            override fun collision(data: ManifoldCollisionData<Body, BodyFixture>): Boolean {
                val b1 = data.body1
                val b2 = data.body2
                val hitSolid = solidBody
                if (!shattered && hitSolid != null) {
                    val other = when {
                        b1 === hitSolid && b2 in colliderBodies -> b2
                        b2 === hitSolid && b1 in colliderBodies -> b1
                        else -> null
                    }
                    if (other != null && pendingShatter == null) {
                        val (px, py, nx, ny) = contactPointAndNormal(data.manifold, hitSolid, b1 === hitSolid)
                        pendingShatter = LetterKick(-1, px, py, nx, ny)
                    }
                    return true
                }
                val letterBody = when {
                    b2 in colliderBodies && b1 in bodyToIndex -> b1
                    b1 in colliderBodies && b2 in bodyToIndex -> b2
                    else -> null
                } ?: return true
                val index = bodyToIndex[letterBody] ?: return true
                if (impactTimes[index] < 0.0) {
                    val (px, py, nx, ny) = contactPointAndNormal(data.manifold, letterBody, b1 === letterBody)
                    impactTimes[index] = (stepIndex + 1) * dt
                    pendingKicks.add(LetterKick(index, px, py, nx, ny))
                }
                return true
            }
        })

        snapshots.add(captureSnapshot())
    }

    private fun contactPointAndNormal(manifold: Manifold, target: Body, targetIsFirst: Boolean): DoubleArray {
        val points = manifold.points
        var px = target.worldCenter.x
        var py = target.worldCenter.y
        if (points.isNotEmpty()) {
            var sx = 0.0
            var sy = 0.0
            for (pt in points) {
                sx += pt.point.x
                sy += pt.point.y
            }
            px = sx / points.size
            py = sy / points.size
        }
        var nx = manifold.normal.x
        var ny = manifold.normal.y
        if (targetIsFirst) {
            nx = -nx
            ny = -ny
        }
        val toTargetX = target.worldCenter.x - px
        val toTargetY = target.worldCenter.y - py
        if (toTargetX * nx + toTargetY * ny < 0.0) {
            nx = -nx
            ny = -ny
        }
        val len = hypot(nx, ny)
        if (len > 1e-6) {
            nx /= len
            ny /= len
        } else {
            val gRad = Math.toRadians(params.gravityAngleDeg)
            nx = -cos(gRad)
            ny = -sin(gRad)
        }
        return doubleArrayOf(px, py, nx, ny)
    }

    private fun addBodyShapeFixtures(target: Body, spec: PhysicsBody, filter: CategoryFilter): Int {
        var added = 0
        if (spec.shape == PhysicsShape.Mesh && spec.mesh != null) {
            for (part in spec.mesh.parts) {
                if (part.size < 3) continue
                val polygon = runCatching {
                    Polygon(*part.map { Vector2(it.x / ppm, it.y / ppm) }.toTypedArray())
                }.getOrNull() ?: continue
                val fixture = target.addFixture(polygon, 1.0, friction, restitution)
                fixture.filter = filter
                added++
            }
        } else if (spec.shape == PhysicsShape.Circle) {
            val fixture = target.addFixture(Geometry.createCircle(spec.width / (2.0 * ppm)), 1.0, friction, restitution)
            fixture.filter = filter
            added++
        }
        if (added == 0) {
            val fixture = target.addFixture(Geometry.createRectangle(spec.width / ppm, spec.height / ppm), 1.0, friction, restitution)
            fixture.filter = filter
            added++
        }
        return added
    }

    private fun setupCollider() {
        val filter = CategoryFilter(2L, 3L)
        when (collider) {
            is TextPhysicsCollider.Floor -> {
                val thickness = 20.0
                val fixture = colliderBody.addFixture(Geometry.createRectangle(4000.0, thickness), 1.0, friction, restitution)
                fixture.filter = filter
                colliderBody.setMass(MassType.INFINITE)
                colliderBody.translate(worldCenterX, collider.y / ppm + thickness * 0.5)
            }
            is TextPhysicsCollider.ScreenEdges -> {
                val w = collider.width.coerceAtLeast(1.0) / ppm
                val h = collider.height.coerceAtLeast(1.0) / ppm
                val thickness = 20.0
                val walls = arrayOf(
                    Triple(w + thickness * 2.0, thickness, w * 0.5 to -thickness * 0.5),
                    Triple(w + thickness * 2.0, thickness, w * 0.5 to h + thickness * 0.5),
                    Triple(thickness, h + thickness * 2.0, -thickness * 0.5 to h * 0.5),
                    Triple(thickness, h + thickness * 2.0, w + thickness * 0.5 to h * 0.5),
                )
                for ((rw, rh, center) in walls) {
                    val rect = Geometry.createRectangle(rw, rh)
                    rect.translate(center.first, center.second)
                    val fixture = colliderBody.addFixture(rect, 1.0, friction, restitution)
                    fixture.filter = filter
                }
                colliderBody.setMass(MassType.INFINITE)
            }
            is TextPhysicsCollider.BodyShape -> {
                val spec = collider.body
                addBodyShapeFixtures(colliderBody, spec, filter)
                val initial = collider.poseAt?.invoke(params.startMs) ?: PhysicsPose(spec.x, spec.y, spec.angle)
                lastColliderPose = initial
                colliderBody.setMass(MassType.INFINITE)
                colliderBody.transform.setTranslation(initial.x / ppm, initial.y / ppm)
                colliderBody.transform.setRotation(Math.toRadians(initial.angle))
            }
        }
        colliderBodies.add(colliderBody)
        world.addBody(colliderBody)
    }

    private fun setupExtraColliders() {
        val filter = CategoryFilter(2L, 3L)
        for (extra in extraColliders) {
            val body = Body()
            if (addBodyShapeFixtures(body, extra.body, filter) == 0) continue
            body.setMass(MassType.INFINITE)
            val initial = extra.poseAt?.invoke(params.startMs) ?: PhysicsPose(extra.body.x, extra.body.y, extra.body.angle)
            body.transform.setTranslation(initial.x / ppm, initial.y / ppm)
            body.transform.setRotation(Math.toRadians(initial.angle))
            val active = params.startMs >= extra.startMs && params.startMs <= extra.endMs
            extraStates.add(ExtraColliderState(extra, body, active, if (active) initial else null))
            colliderBodies.add(body)
            if (active) world.addBody(body)
        }
    }

    private fun setupSolidBody() {
        val body = Body()
        val filter = CategoryFilter(1L, 3L)
        for (i in 0 until count) {
            val pos = letterWorldStarts[i]
            val (w, h) = letterWorldSizes[i]
            val rect = Geometry.createRectangle(w, h)
            rect.rotate(startAngleRad)
            rect.translate(pos.x - worldCenterX, pos.y - worldCenterY)
            val fixture = body.addFixture(rect, 1.0, friction, 0.0)
            fixture.filter = filter
        }
        body.setMass(MassType.NORMAL)
        body.transform.setTranslation(worldCenterX, worldCenterY)
        body.isAtRestDetectionEnabled = false
        solidBody = body
        world.addBody(body)
    }

    private fun spawnLetterBodies(initialStates: List<Triple<Vector2, Double, Vector2>>, initialOmegas: DoubleArray? = null) {
        val filter = CategoryFilter(1L, 3L)
        val inset = if (params.solidUntilImpact) 0.96 else 0.92
        for (i in 0 until count) {
            val (w, h) = letterWorldSizes[i]
            val fw = (w * inset).coerceAtLeast(2.0 / ppm)
            val fh = (h * inset).coerceAtLeast(2.0 / ppm)
            val body = Body()
            val fixture = body.addFixture(Geometry.createRectangle(fw, fh), 1.0, friction, restitution)
            fixture.filter = filter
            body.setMass(MassType.NORMAL)
            body.isAtRestDetectionEnabled = false
            val state = initialStates.getOrNull(i)
            if (state != null) {
                body.transform.setTranslation(state.first.x, state.first.y)
                body.transform.setRotation(state.second)
                body.setLinearVelocity(state.third.x, state.third.y)
                if (initialOmegas != null) body.angularVelocity = initialOmegas[i]
                letterAngles[i] = unwrapAngleDeg(letterAngles[i], Math.toDegrees(state.second))
            } else {
                val pos = letterWorldStarts[i]
                body.transform.setTranslation(pos.x, pos.y)
                body.transform.setRotation(startAngleRad)
                letterAngles[i] = startTransform.rotationDeg()
            }
            letterBodies[i] = body
            bodyToIndex[body] = i
            world.addBody(body)
        }
    }

    private fun shatter(kick: LetterKick) {
        val solid = solidBody ?: return
        shattered = true
        val impactTime = stepIndex * dt
        val center = solid.worldCenter
        val solidVx = solid.linearVelocity.x
        val solidVy = solid.linearVelocity.y
        val solidOmega = solid.angularVelocity
        val solidRot = solid.transform.rotationAngle
        val solidTx = solid.transform.translationX
        val solidTy = solid.transform.translationY
        val cs = cos(solidRot)
        val sn = sin(solidRot)
        val states = ArrayList<Triple<Vector2, Double, Vector2>>(count)
        val omegas = DoubleArray(count)
        val rng = DeterministicRng(params.seed.toLong() * 31L + count * 17L)
        val tx = -kick.normalY
        val ty = kick.normalX

        for (i in 0 until count) {
            impactTimes[i] = impactTime
            val localX = letterWorldStarts[i].x - worldCenterX
            val localY = letterWorldStarts[i].y - worldCenterY
            val wx = solidTx + localX * cs - localY * sn
            val wy = solidTy + localX * sn + localY * cs
            val rx = wx - center.x
            val ry = wy - center.y
            var vx = solidVx - solidOmega * ry
            var vy = solidVy + solidOmega * rx
            val vn = vx * kick.normalX + vy * kick.normalY
            if (vn < 0.0) {
                val bounceBoost = -(1.0 + restitution) * vn
                vx += kick.normalX * bounceBoost
                vy += kick.normalY * bounceBoost
            }
            var dx = wx - kick.pointX
            var dy = wy - kick.pointY
            val dist = hypot(dx, dy)
            if (dist > 1e-4) {
                dx /= dist
                dy /= dist
            } else {
                dx = (i - (count - 1) * 0.5).let { if (abs(it) < 0.01) rng.nextSigned() else it }
                dy = -0.5
                val dLen = hypot(dx, dy).coerceAtLeast(1e-4)
                dx /= dLen
                dy /= dLen
            }
            val jitter = rng.nextSigned() * 0.35
            var sx = dx * 0.72 + kick.normalX * 0.28 + tx * jitter
            var sy = dy * 0.72 + kick.normalY * 0.28 + ty * jitter
            val sLen = hypot(sx, sy).coerceAtLeast(1e-4)
            sx /= sLen
            sy /= sLen
            val mag = params.shatterForce * (0.65 + rng.nextUnit() * 0.65)
            vx += sx * mag
            vy += sy * mag
            omegas[i] = solidOmega + params.spin * rng.nextSigned() * (2.5 + params.shatterForce * 0.8)
            states.add(Triple(Vector2(wx, wy), solidRot + startAngleRad, Vector2(vx, vy)))
        }

        world.removeBody(solid)
        solidBody = null
        spawnLetterBodies(states, omegas)
    }

    private fun applyKick(kick: LetterKick) {
        val body = letterBodies.getOrNull(kick.index) ?: return
        if (params.shatterForce <= 0.0 && params.spin <= 0.0) return
        val rng = DeterministicRng(params.seed.toLong() * 131L + kick.index.toLong() * 977L)
        val tx = -kick.normalY
        val ty = kick.normalX
        var dx = body.worldCenter.x - kick.pointX
        var dy = body.worldCenter.y - kick.pointY
        val dist = hypot(dx, dy)
        if (dist > 1e-4) {
            dx /= dist
            dy /= dist
        } else {
            dx = rng.nextSigned()
            dy = rng.nextSigned()
            val dLen = hypot(dx, dy).coerceAtLeast(1e-4)
            dx /= dLen
            dy /= dLen
        }
        val spread = rng.nextSigned() * 0.35
        val fromCenterX = body.worldCenter.x - worldCenterX
        val fanX = if (abs(fromCenterX) > 0.02) (fromCenterX / 0.8).coerceIn(-1.2, 1.2) else rng.nextSigned() * 0.5
        var sx = fanX * 0.8 + dx * 0.2 + tx * spread
        var sy = kick.normalY * 0.75 + dy * 0.25 + ty * spread
        val sLen = hypot(sx, sy).coerceAtLeast(1e-4)
        sx /= sLen
        sy /= sLen
        val mag = params.shatterForce * (0.5 + rng.nextUnit() * 0.7)
        var vx = body.linearVelocity.x
        var vy = body.linearVelocity.y
        val vn = vx * kick.normalX + vy * kick.normalY
        if (vn < 0.0) {
            val bounceBoost = -(1.0 + restitution) * vn
            vx += kick.normalX * bounceBoost
            vy += kick.normalY * bounceBoost
        }
        body.setLinearVelocity(vx + sx * mag, vy + sy * mag)
        body.angularVelocity += params.spin * rng.nextSigned() * (2.2 + params.shatterForce * 0.7)
    }

    private fun advanceOneStep() {
        stepIndex++
        val stepMs = params.startMs + stepIndex * dt * 1000.0
        if (colliderDynamic && collider is TextPhysicsCollider.BodyShape) {
            val pose = collider.poseAt!!.invoke(stepMs)
            val prev = lastColliderPose
            if (prev != null) {
                colliderBody.setLinearVelocity((pose.x - prev.x) / (ppm * dt), (pose.y - prev.y) / (ppm * dt))
                colliderBody.angularVelocity = Math.toRadians(pose.angle - prev.angle) / dt
            }
            colliderBody.transform.setTranslation(pose.x / ppm, pose.y / ppm)
            colliderBody.transform.setRotation(Math.toRadians(pose.angle))
            lastColliderPose = pose
        }
        for (extra in extraStates) {
            val shouldActive = stepMs >= extra.spec.startMs && stepMs <= extra.spec.endMs
            if (shouldActive != extra.active) {
                extra.active = shouldActive
                if (shouldActive) {
                    val pose = extra.spec.poseAt?.invoke(stepMs) ?: PhysicsPose(extra.spec.body.x, extra.spec.body.y, extra.spec.body.angle)
                    extra.body.setLinearVelocity(0.0, 0.0)
                    extra.body.angularVelocity = 0.0
                    extra.body.transform.setTranslation(pose.x / ppm, pose.y / ppm)
                    extra.body.transform.setRotation(Math.toRadians(pose.angle))
                    extra.lastPose = pose
                    world.addBody(extra.body)
                } else {
                    world.removeBody(extra.body)
                    extra.lastPose = null
                }
                continue
            }
            if (!shouldActive) continue
            val poseAt = extra.spec.poseAt ?: continue
            val pose = poseAt(stepMs)
            val prev = extra.lastPose
            if (prev != null) {
                extra.body.setLinearVelocity((pose.x - prev.x) / (ppm * dt), (pose.y - prev.y) / (ppm * dt))
                extra.body.angularVelocity = Math.toRadians(pose.angle - prev.angle) / dt
            }
            extra.body.transform.setTranslation(pose.x / ppm, pose.y / ppm)
            extra.body.transform.setRotation(Math.toRadians(pose.angle))
            extra.lastPose = pose
        }

        world.step(1, dt)

        val toShatter = pendingShatter
        if (toShatter != null) {
            pendingShatter = null
            shatter(toShatter)
        } else if (pendingKicks.isNotEmpty()) {
            val copy = pendingKicks.toList()
            pendingKicks.clear()
            for (kick in copy) applyKick(kick)
        }

        val solid = solidBody
        if (solid != null) {
            solidAngleDeg = unwrapAngleDeg(solidAngleDeg, Math.toDegrees(solid.transform.rotationAngle))
        } else {
            for (i in 0 until count) {
                val body = letterBodies[i] ?: continue
                letterAngles[i] = unwrapAngleDeg(letterAngles[i], Math.toDegrees(body.transform.rotationAngle))
            }
        }
        if (snapshots.size < maxCachedSteps) snapshots.add(captureSnapshot())
    }

    private fun captureSnapshot(): FloatArray {
        val state = FloatArray(count * 4)
        val solid = solidBody
        if (solid != null) {
            val rot = solid.transform.rotationAngle
            val cs = cos(rot)
            val sn = sin(rot)
            val tx = solid.transform.translationX
            val ty = solid.transform.translationY
            val angle = (solidAngleDeg + startTransform.rotationDeg()).toFloat()
            for (i in 0 until count) {
                val localX = letterWorldStarts[i].x - worldCenterX
                val localY = letterWorldStarts[i].y - worldCenterY
                state[i * 4 + 0] = ((tx + localX * cs - localY * sn) * ppm).toFloat()
                state[i * 4 + 1] = ((ty + localX * sn + localY * cs) * ppm).toFloat()
                state[i * 4 + 2] = angle
                state[i * 4 + 3] = impactTimes[i].toFloat()
            }
        } else {
            for (i in 0 until count) {
                val body = letterBodies[i]
                state[i * 4 + 0] = ((body?.transform?.translationX ?: letterWorldStarts[i].x) * ppm).toFloat()
                state[i * 4 + 1] = ((body?.transform?.translationY ?: letterWorldStarts[i].y) * ppm).toFloat()
                state[i * 4 + 2] = letterAngles[i].toFloat()
                state[i * 4 + 3] = impactTimes[i].toFloat()
            }
        }
        return state
    }

    private fun ensureStep(target: Int) {
        val capped = target.coerceIn(0, maxCachedSteps - 1)
        while (stepIndex < capped) advanceOneStep()
    }

    fun sample(timeMs: Double, layerToWorldNow: Affine2D = startTransform): FloatArray? {
        if (count == 0 || maxGlyphIndex < 0 || timeMs <= params.startMs) return null
        val elapsedSec = ((timeMs - params.startMs) / 1000.0).coerceAtLeast(0.0)
        val exactStep = elapsedSec / dt
        val s0 = floor(exactStep).toInt().coerceIn(0, maxCachedSteps - 1)
        val s1 = (s0 + 1).coerceAtMost(maxCachedSteps - 1)
        val frac = (exactStep - s0).coerceIn(0.0, 1.0).toFloat()
        ensureStep(if (frac > 1e-5f) s1 else s0)
        val a = snapshots[s0.coerceAtMost(snapshots.lastIndex)]
        val b = snapshots[s1.coerceAtMost(snapshots.lastIndex)]
        val inv = layerToWorldNow.inverse()
        val nowRot = layerToWorldNow.rotationDeg()
        val out = FloatArray((maxGlyphIndex + 1) * 4)
        for (k in 0..maxGlyphIndex) out[k * 4 + 3] = 1f

        for (i in 0 until count) {
            val glyph = activeGlyphs[i]
            val o = i * 4
            val wx = a[o + 0] + (b[o + 0] - a[o + 0]) * frac
            val wy = a[o + 1] + (b[o + 1] - a[o + 1]) * frac
            val wAngle = a[o + 2] + (b[o + 2] - a[o + 2]) * frac
            val impact = a[o + 3]
            val localX = inv.mapX(wx.toDouble(), wy.toDouble())
            val localY = inv.mapY(wx.toDouble(), wy.toDouble())
            val alpha = if (params.fadeAfterImpact && impact >= 0f) {
                val since = elapsedSec - impact.toDouble()
                if (since <= params.fadeDelaySec) 1f
                else (1.0 - (since - params.fadeDelaySec) / params.fadeDurationSec.coerceAtLeast(1e-4)).coerceIn(0.0, 1.0).toFloat()
            } else 1f
            val slot = glyph.index * 4
            out[slot + 0] = (localX - glyph.centerX).toFloat()
            out[slot + 1] = (localY - glyph.centerY).toFloat()
            out[slot + 2] = (wAngle - nowRot).toFloat()
            out[slot + 3] = alpha
        }
        return out
    }

    private fun unwrapAngleDeg(previous: Double, next: Double): Double {
        var delta = (next - previous) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        return previous + delta
    }

    companion object {
        const val MaxLetters = 512
        const val MaxCachedSteps = 7200
    }
}
