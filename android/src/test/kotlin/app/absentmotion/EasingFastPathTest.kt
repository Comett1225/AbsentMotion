package app.absentmotion

import app.absentmotion.model.Easing
import app.absentmotion.model.XmlNode
import app.absentmotion.model.valueAt
import org.junit.Assert.assertEquals
import org.junit.Test

class EasingFastPathTest {
    private val us = floatArrayOf(-0.1f, 0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f, 1.1f)

    private val reference = mapOf(
        "cubicBezier 0.42 0 1 1" to floatArrayOf(
            -0f, 0f, 0.0170266125f, 0.0934646577f, 0.315356821f, 0.621860504f, 0.839427769f, 1f, 1.17241383f,
        ),
        "cubicBezier 0.42 0 0.58 1" to floatArrayOf(
            -0f, 0f, 0.0197224487f, 0.129161909f, 0.5f, 0.870838106f, 0.980277538f, 1f, 1f,
        ),
        "cubicBezier 0 0 0.58 1" to floatArrayOf(
            -0.172413796f, 0f, 0.160572231f, 0.378139526f, 0.684643209f, 0.906535327f, 0.982973397f, 1f, 1f,
        ),
        "cubicBezier 0.25 0.1 0.25 1" to floatArrayOf(
            -0.0400000028f, 0f, 0.0947950035f, 0.408510596f, 0.80240339f, 0.960459054f, 0.994316459f, 1f, 1f,
        ),
        "cubicBezier 0.34 1.56 0.64 1" to floatArrayOf(
            -0.458823502f, 0f, 0.40393278f, 0.816289067f, 1.08740115f, 1.05964684f, 1.01261437f, 1f, 1f,
        ),
        "reverse cubicBezier 0.42 0 0.58 1" to floatArrayOf(
            0f, 0f, 0.0197224468f, 0.129161894f, 0.5f, 0.870838106f, 0.980277538f, 1f, 1f,
        ),
        "cubicBezier -0.2 0 1.2 1" to floatArrayOf(
            -0.100000001f, 0f, 0.100008704f, 0.25f, 0.5f, 0.75f, 0.899991274f, 1f, 1.10000002f,
        ),
        "cubicBezier 0.6 -0.28 0.735 1.045" to floatArrayOf(
            0.0466666669f, -0f, -0.0331357345f, -0.0248737447f, 0.190089837f, 0.684618294f, 0.952513397f, 1f, 0.983018875f,
        ),
    )

    @Test fun cubicBezierMatchesTheEngineCurve() {
        for ((text, expected) in reference) {
            val easing = Easing.parse(text)
            assertEquals("type for $text", "cubicBezier", easing.type)
            for (i in us.indices) assertEquals("$text at ${us[i]}", expected[i], easing.at(us[i]), 1e-6f)
        }
    }

    @Test fun keyframeInterpolationUsesTheSameCurve() {
        val node = XmlNode.parse("""<rotation value="0"><kf t="0" v="0"/><kf t="1" v="100" e="cubicBezier 0.34 1.56 0.64 1"/></rotation>""")
        assertEquals(0f, node.valueAt(0f)!!.toFloat(), 1e-4f)
        assertEquals(108.740115f, node.valueAt(0.5f)!!.toFloat(), 1e-3f)
        assertEquals(100f, node.valueAt(1f)!!.toFloat(), 1e-4f)
    }
}
