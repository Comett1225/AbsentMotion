package app.absentmotion.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSeekTest {
    @Test fun onlyFormatsThatSeekNeedASeekableFolder() {
        assertFalse(needsSeek("application/octet-stream"))
        assertFalse(needsSeek(AudioFormat.Mp3.mime))
        assertFalse(needsSeek("image/gif"))
        AudioFormat.entries.filter { it != AudioFormat.Mp3 }.forEach { assertTrue(it.name, needsSeek(it.mime)) }
        Container.entries.forEach { assertTrue(it.name, needsSeek(it.mime)) }
    }
}
