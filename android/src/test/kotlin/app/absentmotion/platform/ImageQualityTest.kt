package app.absentmotion.platform

import app.absentmotion.export.ImageKind
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageQualityTest {
    @Test fun lossyWebpAtFullQualityStaysLossyOnAndroid10() {
        assertEquals(99, imageQuality(ImageKind.Webp, 100, 29))
        assertEquals(85, imageQuality(ImageKind.Webp, 85, 29))
        assertEquals(100, imageQuality(ImageKind.Webp, 100, 30))
        assertEquals(100, imageQuality(ImageKind.Jpeg, 100, 29))
        assertEquals(100, imageQuality(ImageKind.WebpLossless, 50, 29))
        assertEquals(100, imageQuality(ImageKind.Png, 50, 34))
    }
}
