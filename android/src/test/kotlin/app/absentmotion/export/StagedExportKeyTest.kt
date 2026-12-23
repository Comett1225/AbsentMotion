package app.absentmotion.export

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StagedExportKeyTest {
    private val xml = """<scene title="p" width="1080" height="1920" fps="30" totalTime="2000"><shape id="1" startTime="0" endTime="2000" /></scene>"""

    @Test fun theSameProjectAndSettingsGiveTheSameKeyLater() {
        val scene = Scene.parse(xml)
        val settings = ExportSettings(1080, 30)
        val first = StagedExports.key(scene, settings, ExportKind.Video, 0)
        Thread.sleep(5)
        assertEquals(first, StagedExports.key(Scene.parse(scene.toXml()), settings, ExportKind.Video, 0))
    }

    @Test fun aChangeInTheProjectOrTheSettingsGivesANewKey() {
        val scene = Scene.parse(xml)
        val settings = ExportSettings(1080, 30)
        val key = StagedExports.key(scene, settings, ExportKind.Video, 0)
        assertNotEquals(key, StagedExports.key(Scene.parse(xml.replace("endTime=\"2000\"", "endTime=\"1500\"")), settings, ExportKind.Video, 0))
        assertNotEquals(key, StagedExports.key(scene, settings.copy(fps = 60), ExportKind.Video, 0))
        assertNotEquals(key, StagedExports.key(scene, settings.copy(codec = Codec.Hevc), ExportKind.Video, 0))
    }

    @Test fun replacingAMediaFileOnDiskGivesANewKey() {
        val scene = Scene.parse(xml.replace("<shape id=\"1\" ", "<shape id=\"1\" fillType=\"media\" fillVideo=\"file:/clip.mp4\" "))
        val settings = ExportSettings(1080, 30)
        val before = StagedExports.mediaVersions(scene) { "1:2:100:5" }
        val after = StagedExports.mediaVersions(scene) { "1:2:120:9" }
        assertTrue("file:/clip.mp4" in before)
        assertEquals(StagedExports.key(scene, settings, ExportKind.Video, 0, media = before), StagedExports.key(scene, settings, ExportKind.Video, 0, media = before))
        assertNotEquals(StagedExports.key(scene, settings, ExportKind.Video, 0, media = before), StagedExports.key(scene, settings, ExportKind.Video, 0, media = after))
    }

    @Test fun onlyAnExportThatPassedItsCheckIsShownAgain() {
        val file = java.io.File.createTempFile("staged", ".mp4").apply { deleteOnExit() }
        val record = java.io.File(file.path + ".checked").apply { deleteOnExit() }
        try {
            assertFalse(StagedExports.reusable(file))
            StagedExports.markChecked(file, Verification(listOf(app.absentmotion.i18n.txt(app.absentmotion.R.string.export_error_no_sound)), 0, false, null, 0))
            assertFalse(StagedExports.reusable(file))
            StagedExports.markChecked(file, Verification(emptyList(), 1_000_000, true, true, 5))
            assertTrue(StagedExports.reusable(file))
            assertNull(StagedExports.checkedBefore(file))
            StagedExports.markChecked(file, Verification(emptyList(), 0, null, null, 0, unchecked = true))
            assertTrue(StagedExports.reusable(file))
            assertTrue(StagedExports.checkedBefore(file)!!.let { it.ok && it.unchecked })
            StagedExports.markChecked(file, null)
            assertTrue(StagedExports.reusable(file))
            assertNull(StagedExports.checkedBefore(file))
        } finally {
            record.delete()
        }
    }

    @Test fun anExportSavedAfterItsScreenClosedComesBackAsSaved() {
        val file = java.io.File.createTempFile("staged", ".mp4").apply { deleteOnExit() }
        assertNull(StagedExports.savedWhere(file, "First") { true })
        StagedExports.markSaved(file, "First", "content://media/1", "Movies/AbsentMotion")
        assertEquals("Movies/AbsentMotion", StagedExports.savedWhere(file, "First") { it == "content://media/1" })
        java.io.File(file.path + ".saved").delete()
    }

    @Test fun aRenamedOrDeletedSaveIsNotReportedAsSaved() {
        val file = java.io.File.createTempFile("staged", ".mp4").apply { deleteOnExit() }
        StagedExports.markSaved(file, "First", "content://media/1", "Movies/AbsentMotion")
        assertNull(StagedExports.savedWhere(file, "Second") { true })
        assertNull(StagedExports.savedWhere(file, "First") { false })
        java.io.File(file.path + ".saved").writeText("Movies/AbsentMotion")
        assertNull(StagedExports.savedWhere(file, "First") { true })
        java.io.File(file.path + ".saved").delete()
    }

    @Test fun anExportThatFinishesOutOfSightIsSavedWithoutWaitingForTheScreen() {
        assertTrue(StagedExports.savesByItself(screenOpen = true, watched = false))
        assertTrue(StagedExports.savesByItself(screenOpen = false, watched = false))
        assertTrue(StagedExports.savesByItself(screenOpen = false, watched = true))
        assertFalse(StagedExports.savesByItself(screenOpen = true, watched = true))
    }
}
