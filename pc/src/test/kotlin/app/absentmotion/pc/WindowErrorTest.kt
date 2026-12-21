package app.absentmotion.pc

import app.absentmotion.pc.engine.NativeLoad
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowErrorTest {
    @Test fun anErrorWithoutTextNamesItsKind() {
        val error = ConcurrentModificationException()
        val shown = NativeLoad.named(error)
        assertTrue(shown.message.orEmpty(), shown.message.orEmpty().endsWith("ConcurrentModificationException"))
        assertSame(error, shown.cause)
    }

    @Test fun anErrorWithTextIsKept() {
        val error = IllegalStateException("engine")
        assertSame(error, NativeLoad.named(error))
    }
}
