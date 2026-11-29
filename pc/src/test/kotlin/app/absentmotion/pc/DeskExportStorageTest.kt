package app.absentmotion.pc

import app.absentmotion.export.ExportDebug
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.export.StorageFullException
import app.absentmotion.export.storageFailure
import app.absentmotion.i18n.AppText
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
