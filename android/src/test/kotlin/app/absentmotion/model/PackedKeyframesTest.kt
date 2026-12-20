package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackedKeyframesTest {
    @Test fun roundTripsScalarAndVectorKeyframes() {
        val src = listOf(
            Keyframe(0f, "0", null),
            Keyframe(0.5f, "0.5", "cubicBezier 0.2 0.0 0.8 1.0"),
            Keyframe(1f, "1", "cubicBezier 0.2 0.0 0.8 1.0"),
        )
        val packed = PackedKeyframes.pack(src)
        assertTrue(packed.isPacked)
        assertEquals(3, packed.count)
        assertEquals(1, packed.arity)
        assertEquals(0.5f, packed.valueAt(1), 1e-6f)
        val restored = packed.toKeyframes()
        assertEquals(src.map { it.t }, restored.map { it.t })
        assertEquals(src.map { it.e }, restored.map { it.e })
        assertEquals(0f, restored[0].v.toFloat(), 1e-6f)
        assertEquals(0.5f, restored[1].v.toFloat(), 1e-6f)
        assertEquals(1f, restored[2].v.toFloat(), 1e-6f)

        val vec = listOf(Keyframe(0f, "10,20", null), Keyframe(1f, "30,40", null))
        val packedVec = PackedKeyframes.pack(vec)
        assertTrue(packedVec.isPacked)
        assertEquals(2, packedVec.arity)
        assertEquals(20f, packedVec.valueAt(0, 1), 1e-6f)
        assertEquals(30f, packedVec.valueAt(1, 0), 1e-6f)
    }

    @Test fun fallsBackSafelyOnExtraAttributesOrNonNumericValues() {
        val withExtra = listOf(Keyframe(0f, "1", extra = mapOf("foo" to "bar")))
        assertFalse(PackedKeyframes.pack(withExtra).isPacked)
        assertEquals(withExtra, PackedKeyframes.pack(withExtra).toKeyframes())
        val nonNum = listOf(Keyframe(0f, "#ff0000"))
        assertFalse(PackedKeyframes.pack(nonNum).isPacked)
    }

    @Test fun packedMemoryIsMuchSmallerThanObjectListForHeavyScenes() {
        val heavy = List(2000) { i -> Keyframe(i / 2000f, "${i * 0.5f}", "linear") }
        val packed = PackedKeyframes.pack(heavy)
        assertTrue(packed.isPacked)
        assertTrue(packed.estimatedBytes() < heavy.size * 32L)
    }
}
