package app.absentmotion.effects

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test

class AddedEffectSampleTest {
    @Test fun addedEffectsPreviewOnTheSamplePhoto() {
        val sample = requireNotNull(addedEffectSample(Context()))
        assertEquals(512 to 512, sample.width to sample.height)
    }
}
