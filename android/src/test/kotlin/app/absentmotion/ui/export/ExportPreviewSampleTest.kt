package app.absentmotion.ui.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportPreviewSampleTest {
    @Test fun aFourKPictureIsPreviewedAtHalfSize() {
        assertEquals(1, previewSample(0))
        assertEquals(1, previewSample(1920))
        assertEquals(1, previewSample(2048))
        assertEquals(2, previewSample(2049))
        assertEquals(2, previewSample(3840))
        assertEquals(4, previewSample(7680))
        for (side in listOf(2049, 3840, 4096, 5000, 7680, 8192)) assertEquals(side.toString(), true, side / previewSample(side) <= 2048)
    }
}
