package app.absentmotion.ui.home

import androidx.compose.ui.graphics.ImageBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbKeeperTest {
    @Test fun onlyTheMostRecentOffScreenThumbnailsAreKept() {
        val thumbs = HashMap<String, ImageBitmap?>()
        val files = HashMap<String, String>()
        val keeper = ThumbKeeper(thumbs, files, keep = 3)
        keeper.shown("twice")
        thumbs["twice"] = null
        for (i in 0 until 10) {
            keeper.shown("$i")
            thumbs["$i"] = null
            files["$i"] = "file $i"
        }
        keeper.shown("twice")
        keeper.hidden("twice")
        for (i in 0 until 10) keeper.hidden("$i")
        assertEquals(setOf("twice", "7", "8", "9"), thumbs.keys)
        assertEquals(setOf("7", "8", "9"), files.keys)
        keeper.hidden("twice")
        keeper.shown("8")
        keeper.shown("new")
        thumbs["new"] = null
        keeper.hidden("new")
        assertTrue("8" in thumbs)
        assertEquals(setOf("twice", "8", "9", "new"), thumbs.keys)
    }

    @Test fun aThumbnailThatFailsIsTriedAgainAFewTimesThenLeftBlank() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val late = withRetries(3, 1) { calls++; if (calls < 3) Result.failure(Exception()) else Result.success("ok") }
        assertEquals("ok", late.getOrNull())
        calls = 0
        val never = withRetries(3, 1) { calls++; Result.failure<String>(Exception()) }
        assertTrue(never.isFailure)
        assertEquals(3, calls)
    }
}
