package app.absentmotion.library

import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRelinkTest {
    private fun media(vararg attrs: Pair<String, String>) = MediaDeclaration(XmlNode("media", mapOf("uri" to "content://gone/1", *attrs)))
    private val known = media("filename" to "IMG_0001.jpg", "size" to "2048")

    @Test fun oneMatchingFileIsRelinked() {
        assertEquals(7L, MediaRelink.pick(known, sequenceOf(7L)))
    }

    @Test fun twoMatchingFilesLeaveTheMediaMissing() {
        assertNull(MediaRelink.pick(known, sequenceOf(7L, 8L)))
        assertNull(MediaRelink.pick(known, generateSequence(1L) { it + 1 }))
    }

    @Test fun noMatchOrNoKnownSizeOrNameLeavesTheMediaMissing() {
        assertNull(MediaRelink.pick(known, emptySequence()))
        assertNull(MediaRelink.pick(media("filename" to "IMG_0001.jpg"), sequenceOf(7L)))
        assertNull(MediaRelink.pick(media("size" to "2048"), sequenceOf(7L)))
    }

    @Test fun lookupUsesTitleAndStripsFolderPathsAndInfersTypeFromExtension() {
        val titled = media("title" to "clip.MP4", "size" to "4096")
        assertEquals("clip.MP4", MediaRelink.lookupName(titled))
        assertEquals("video", MediaRelink.lookupKind(titled))
        assertTrue(MediaRelink.canAutoFind(titled))
        assertEquals(9L, MediaRelink.pick(titled, sequenceOf(9L)))

        val pathed = media("filename" to "/storage/emulated/0/Pictures/photo.JPG", "size" to "1024")
        assertEquals("photo.JPG", MediaRelink.lookupName(pathed))
        assertEquals("image", MediaRelink.lookupKind(pathed))
        assertTrue(MediaRelink.canAutoFind(pathed))

        val sound = media("filename" to "song.m4a", "size" to "8192")
        assertEquals("audio", MediaRelink.lookupKind(sound))
        assertTrue(MediaRelink.canAutoFind(sound))

        val idOnly = media()
        assertEquals("", MediaRelink.lookupName(idOnly))
        assertNull(MediaRelink.lookupKind(idOnly))
        assertFalse(MediaRelink.canAutoFind(idOnly))

        val noSize = media("filename" to "photo.jpg")
        assertFalse(MediaRelink.canAutoFind(noSize))
    }
}
