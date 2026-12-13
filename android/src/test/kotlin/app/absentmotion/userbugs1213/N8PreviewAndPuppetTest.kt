package app.absentmotion.userbugs1213

import app.absentmotion.engine.previewScaleFix
import org.junit.Assert.assertEquals
import org.junit.Test

class N8PreviewAndPuppetTest {
    @Test fun previewScaleFixCompensatesPendingSurfaceResize() {
        assertEquals(2f, previewScaleFix(1000, 2, 1000), 1e-5f)
        assertEquals(1f, previewScaleFix(1000, 2, 500), 1e-5f)
        assertEquals(0.5f, previewScaleFix(1000, 1, 500), 1e-5f)
        assertEquals(1f, previewScaleFix(0, 2, 500), 1e-5f)
        assertEquals(1f, previewScaleFix(1000, 2, 0), 1e-5f)
    }
}
