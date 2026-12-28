package app.absentmotion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PipelineCacheTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aPhoneSoftwareUpdateStartsAFreshCacheAndRemovesOnlyTheOldCaches() {
        val cache = folder.root
        fun names() = cache.list().orEmpty().sorted()
        File(cache, "gpu-60").mkdirs()
        File(cache, "gpu-60/graphite.bin").writeText("old")
        File(cache, "http").mkdirs()
        File(cache, "http/list.body").writeText("kept")
        File(cache, "gpu-notes.txt").writeText("kept")

        val before = pipelineCacheDir(cache, 61, "maker/phone:16/A/1").also { it.mkdirs() }
        File(before, "graphite.bin").writeText("of the old software")
        assertEquals(before, pipelineCacheDir(cache, 61, "maker/phone:16/A/1"))
        assertEquals("of the old software", File(before, "graphite.bin").readText())

        val after = pipelineCacheDir(cache, 61, "maker/phone:17/B/2")
        assertNotEquals(before, after)
        assertEquals(listOf("gpu-notes.txt", "http"), names())
        assertEquals("kept", File(cache, "http/list.body").readText())
    }
}
