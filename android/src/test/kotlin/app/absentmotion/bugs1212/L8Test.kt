package app.absentmotion.bugs1212

import app.absentmotion.media.sharedPictureLimit
import org.junit.Assert.assertEquals
import org.junit.Test

class L8Test {
    private val mb = 1L shl 20

    @Test fun aFewPicturesKeepTheFullLimit() {
        assertEquals(4096, sharedPictureLimit(4096, 1920, 3, 512 * mb))
        assertEquals(4096, sharedPictureLimit(4096, 1920, 300, 0))
    }

    @Test fun manyPicturesShareTheBudget() {
        assertEquals(2304, sharedPictureLimit(4096, 1920, 30, 512 * mb))
        assertEquals(2048, sharedPictureLimit(4096, 1920, 300, 512 * mb))
    }

    @Test fun theLimitNeverDropsBelowTheProjectSize() {
        assertEquals(3840, sharedPictureLimit(7680, 3840, 100, 100 * mb))
        assertEquals(2048, sharedPictureLimit(2048, 3840, 100, 100 * mb))
    }
}
