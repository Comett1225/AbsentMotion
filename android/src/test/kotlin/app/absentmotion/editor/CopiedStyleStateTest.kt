package app.absentmotion.editor

import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertTrue
import org.junit.Test

class CopiedStyleStateTest {
    @Test fun menusSeeANewCopyWithoutAnotherChange() {
        var tracked = 0
        Snapshot.observe(readObserver = { tracked++ }) { copiedLayerForStyle }
        assertTrue(tracked > 0)
    }
}
