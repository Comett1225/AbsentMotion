package app.absentmotion.export

import org.junit.Assert.assertEquals
import org.junit.Test

class EncoderOrderTest {
    private data class Candidate(val name: String, val hardware: Boolean, val width: Int, val height: Int, val bad: Boolean = false)

    private fun order(vararg c: Candidate) = encoderOrder(c.toList(), { it.bad }, { it.hardware }, { it.width == 960 && it.height == 540 }).map { it.name }

    @Test fun aPaddedHardwareEncoderComesBeforeTheExactSoftwareOne() {
        assertEquals(listOf("hw", "sw"), order(Candidate("sw", false, 960, 540), Candidate("hw", true, 960, 544)))
    }

    @Test fun anExactHardwareEncoderComesBeforeAPaddedOne() {
        assertEquals(listOf("exact", "padded", "sw"), order(Candidate("sw", false, 960, 540), Candidate("padded", true, 960, 544), Candidate("exact", true, 960, 540)))
    }

    @Test fun anEncoderThatFailedBeforeGoesLast() {
        assertEquals(listOf("sw", "hw"), order(Candidate("hw", true, 960, 544, bad = true), Candidate("sw", false, 960, 540)))
    }
}
