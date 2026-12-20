package app.absentmotion.pc

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.absentmotion.desk.DeskTransfer
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.ui.home.installerName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

class Review2FixesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun readWriteOutputStreamPreservesExistingTail() {
        val file = tmp.newFile("sample.bin").apply { writeBytes("abcdef".toByteArray()) }
        ContentResolver.openOutputStream(Uri.fromFile(file), "rw")!!.use { it.write("XY".toByteArray()) }
        assertEquals("XYcdef", file.readText())
    }

    @Test fun retrieverRejectsFileDescriptor() {
        val retriever = MediaMetadataRetriever()
        val failed = try {
            retriever.setDataSource(FileDescriptor())
            false
        } catch (_: IOException) {
            true
        }
        assertTrue(failed)
    }

    @Test fun nullClipboardPreservesInAppLayerCopyAndOtherContentClearsIt() {
        val previous = DeskTransfer.board
        try {
            DeskTransfer.board = { null }
            assertTrue(DeskTransfer.layersOnClipboard())
            val board = java.awt.datatransfer.Clipboard("test")
            DeskTransfer.board = { board }
            board.setContents(java.awt.datatransfer.StringSelection("text"), null)
            assertFalse(DeskTransfer.layersOnClipboard())
            DeskTransfer.markLayers()
            assertTrue(DeskTransfer.layersOnClipboard())
        } finally {
            DeskTransfer.board = previous
        }
    }

    @Test fun installerNameDoesNotMatchVersionPrefix() {
        val picked = installerName(listOf("AbsentMotion-1.20.msi", "AbsentMotion-1.2.msi"), "1.2", "Windows 11", "amd64")
        assertEquals("AbsentMotion-1.2.msi", picked)
    }

    @Test fun discardAbandonedKeepsLiveProcessExports() {
        val data = tmp.newFolder("data")
        val previous = System.getProperty("am.data")
        System.setProperty("am.data", data.absolutePath)
        try {
            val exportDir = tmp.newFolder("exports")
            val part = File(exportDir, ".export-live.part").apply { writeText("live") }
            val side = File(exportDir, ".part-live.mp4").apply { writeText("tmp") }
            val pending = File(android.content.Desk.context.filesDir, "export-pending.txt").apply {
                parentFile?.mkdirs()
                writeText("${ProcessHandle.current().pid()}\t${part.absolutePath}\n")
            }
            MediaStoreExport(Context()).discardAbandoned()
            assertTrue(part.exists())
            assertTrue(side.exists())
            assertTrue(pending.exists())
        } finally {
            if (previous == null) System.clearProperty("am.data") else System.setProperty("am.data", previous)
        }
    }
}
