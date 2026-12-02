package app.absentmotion.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MediaInboxTest {
    @Test fun copiedOrDraggedTextOnlyGivesHttpsMediaLinks() {
        assertEquals(listOf("https://images.example.com/cat.gif"), mediaLinks("<p><img src=\"https://images.example.com/cat.gif\" alt=\"cat\"></p>", null, "cat"))
        assertEquals(listOf("https://example.com/clip.mp4"), mediaLinks(null, null, "  https://example.com/clip.mp4\n"))
        assertTrue(mediaLinks(null, null, "http://example.com/a.png").isEmpty())
        assertTrue(mediaLinks(null, null, "look at https://example.com/a.png").isEmpty())
    }

    @Test fun movingLinksAreDownloadedInsteadOfTheStillFrame() {
        assertTrue(movingLink("https://example.com/a/cat.GIF?size=2"))
        assertTrue(movingLink("https://example.com/clip.webm"))
        assertTrue(movingLink("data:image/gif;base64,R0lGOD"))
        assertFalse(movingLink("https://example.com/photo.jpg"))
        assertFalse(movingLink("data:image/png;base64,iVBORw0K"))
    }

    @Test fun dataLinksBecomeFilesWithTheRightExtension() {
        val folder = Files.createTempDirectory("inbox").toFile()
        try {
            val file = fetchMedia("data:image/gif;base64,R0lGODlhAQABAAAAACw=", folder)
            assertEquals("gif", file.extension)
            assertEquals("GIF89a", file.readBytes().copyOf(6).decodeToString())
            assertTrue(runCatching { fetchMedia("data:text/plain;base64,aGVsbG8=", folder) }.isFailure)
            assertEquals(1, folder.listFiles()!!.size)
        } finally { folder.deleteRecursively() }
    }
}
