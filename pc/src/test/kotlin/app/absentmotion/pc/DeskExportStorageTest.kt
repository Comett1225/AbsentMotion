package app.absentmotion.pc

import app.absentmotion.export.ExportDebug
import app.absentmotion.export.ExportError
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.export.StorageFullException
import app.absentmotion.export.storageFailure
import app.absentmotion.i18n.AppText
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeskExportStorageTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aFullExportReportsTheConfiguredVolumeAndOutputSize() {
        val originalRoot = System.getProperty("am.exports")
        val originalFree = ExportDebug.fakeFreeBytes
        val root = tmp.newFolder("Export volume")
        try {
            System.setProperty("am.exports", root.path)
            ExportDebug.fakeFreeBytes = 6L shl 20
            val store = MediaStoreExport(android.content.Desk.context)
            val mime = "video/mp4"
            val failure = runCatching { store.open(null, "test.mp4", mime) }.exceptionOrNull() as StorageFullException
            assertTrue(failure.message.contains("computer"))
            val space = requireNotNull(failure.space)
            assertEquals(root.resolve(app.absentmotion.desk.DeskOs.videosFolder).resolve("AbsentMotion").path, space.location)
            assertEquals(6L shl 20, space.availableBytes)
            val body = AppText.get(space.details(80L shl 20))
            assertEquals(listOf(space.location, "Available space · 6MB", "Estimated file size · 80MB"), body.lines())
            assertEquals(emptyList<File>(), root.walk().filter { it.isFile }.toList())
        } finally {
            ExportDebug.fakeFreeBytes = originalFree
            if (originalRoot == null) System.clearProperty("am.exports") else System.setProperty("am.exports", originalRoot)
        }
    }

    @Test fun unrelatedWriteErrorsKeepTheirOriginalReason() {
        assertNull(storageFailure(IOException("Permission denied")) { error("No storage lookup needed") })
    }

    @Test fun defaultExportUsesItsOwnFolderAndNamesItWhenCreationFails() {
        val originalRoot = System.getProperty("am.exports")
        val root = tmp.newFolder("Vídeos redirecionados")
        try {
            System.setProperty("am.exports", root.path)
            val store = MediaStoreExport(android.content.Desk.context)
            val mime = "video/mp4"
            val videos = root.resolve(app.absentmotion.desk.DeskOs.videosFolder)
            val folder = videos.resolve("AbsentMotion")
            videos.writeText("blocks folder creation")

            assertNull(store.storage(mime).availableBytes)
            val failure = runCatching { store.open(null, "test.mp4", mime) }.exceptionOrNull() as ExportError
            assertTrue(failure.message.contains("Cannot create the export folder"))
            assertTrue(failure.message.contains(folder.path))

            assertTrue(videos.delete())
            store.save(null, "test.mp4", mime) { it.write(42) }
            assertEquals(listOf(42.toByte()), folder.resolve("test.mp4").readBytes().toList())
        } finally {
            if (originalRoot == null) System.clearProperty("am.exports") else System.setProperty("am.exports", originalRoot)
        }
    }
}
