package app.absentmotion.userbugs1213

import app.absentmotion.media.Mesh
import app.absentmotion.media.parseModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

class N3SkinnedMirroredWindingTest {
    private fun faceNormalZ(mesh: Mesh, triangle: Int): Float {
        val p = mesh.positions
        val a = mesh.triangles[triangle * 3] * 3
        val b = mesh.triangles[triangle * 3 + 1] * 3
        val c = mesh.triangles[triangle * 3 + 2] * 3
        val ux = p[b] - p[a]
        val uy = p[b + 1] - p[a + 1]
        val uz = p[b + 2] - p[a + 2]
        val vx = p[c] - p[a]
        val vy = p[c + 1] - p[a + 1]
        val vz = p[c + 2] - p[a + 2]
        val nx = uy * vz - uz * vy
        val ny = uz * vx - ux * vz
        val nz = ux * vy - uy * vx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        return nz / len
    }

    private fun mirroredLimbGltf(): ByteArray {
        val n = 6
        val buf = ByteBuffer.allocate(n * 32 + 12 + 4 + 128).order(ByteOrder.LITTLE_ENDIAN)
        val pos = floatArrayOf(
            0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f,
            2f, 0f, 0f, 3f, 0f, 0f, 2f, 1f, 0f,
        )
        for (v in pos) buf.putFloat(v)
        val jointsAt = buf.position()
        for (i in 0 until 3) buf.put(byteArrayOf(0, 0, 0, 0))
        for (i in 0 until 3) buf.put(byteArrayOf(1, 0, 0, 0))
        val weightsAt = buf.position()
        for (i in 0 until n) { buf.putFloat(1f); buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(0f) }
        val indicesAt = buf.position()
        for (i in intArrayOf(0, 1, 2, 3, 4, 5)) buf.putShort(i.toShort())
        val invAt = (buf.position() + 3) / 4 * 4
        buf.position(invAt)
        for (j in 0..1) for (i in 0..15) buf.putFloat(if (i % 5 == 0) 1f else 0f)
        val bytes = buf.array().copyOf(invAt + 128)
        val uri = "data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(bytes)
        return """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0,1,2]}],
            "nodes":[{"name":"Right"},{"name":"Left","scale":[-1,1,1]},{"mesh":0,"skin":0}],
            "skins":[{"joints":[0,1],"inverseBindMatrices":4}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"JOINTS_0":1,"WEIGHTS_0":2},"indices":3}]}],
            "buffers":[{"byteLength":${bytes.size},"uri":"$uri"}],
            "bufferViews":[
              {"buffer":0,"byteOffset":0,"byteLength":${n * 12}},
              {"buffer":0,"byteOffset":$jointsAt,"byteLength":${n * 4}},
              {"buffer":0,"byteOffset":$weightsAt,"byteLength":${n * 16}},
              {"buffer":0,"byteOffset":$indicesAt,"byteLength":12},
              {"buffer":0,"byteOffset":$invAt,"byteLength":128}
            ],
            "accessors":[
              {"bufferView":0,"componentType":5126,"count":$n,"type":"VEC3"},
              {"bufferView":1,"componentType":5121,"count":$n,"type":"VEC4"},
              {"bufferView":2,"componentType":5126,"count":$n,"type":"VEC4"},
              {"bufferView":3,"componentType":5123,"count":6,"type":"SCALAR"},
              {"bufferView":4,"componentType":5126,"count":2,"type":"MAT4"}
            ]}""".toByteArray()
    }

    @Test fun mirroredJointFlipsOnlyItsOwnTrianglesWinding() {
        val data = mirroredLimbGltf()
        for (skin in listOf(false, true)) {
            val mesh = parseModel("limb.gltf", data, { null }, skin = skin)
            assertEquals(2, mesh.triangleCount)
            val nz0 = faceNormalZ(mesh, 0)
            val nz1 = faceNormalZ(mesh, 1)
            assertTrue("skin=$skin nz0=$nz0 nz1=$nz1", nz0 < -0.9f && nz1 < -0.9f)
        }
    }
}
