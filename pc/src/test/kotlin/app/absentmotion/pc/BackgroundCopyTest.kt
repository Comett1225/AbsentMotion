package app.absentmotion.pc

import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.addPicked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BackgroundCopyTest {
    private val repo = File("..").canonicalFile

    private fun bigVideo(): File {
        val file = File("build/background-copy/big video.mp4").apply { parentFile.mkdirs() }
        val padding = 40 shl 20
        file.outputStream().use { out ->
            out.write(repo.resolve("testdata/media/test-video.mp4").readBytes())
            val size = padding + 8
            out.write(byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte(), 'f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte()))
            val block = ByteArray(1 shl 20)
            repeat(padding / block.size) { out.write(block) }
        }
        return file
    }

    @Test fun aBigPickedVideoShowsAtOnceAndMovesIntoTheProjectWhenItsCopyIsDone() {
        System.setProperty("am.data", File("build/background-copy-data").also { it.deleteRecursively() }.absolutePath)
        val source = bigVideo()
        val sourceUri = android.net.Uri.fromFile(source).toString()
        val app = DeskAppState()
        val state = runBlocking { app.openNow(app.store.create(Scene.parse("""<scene width="1080" height="1080" fps="30" totalTime="5000"></scene>"""))) }!!
        val copies = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        state.copyScope = copies
        try {
            runBlocking { state.addPicked(android.content.Desk.context, android.net.Uri.parse(sourceUri)) }
            val video = state.scene.layers.single { it.node["fillVideo"] != null }
            assertEquals("the clip is added before its copy is made", sourceUri, video.node["fillVideo"])
            val until = System.currentTimeMillis() + 60_000
            while (state.scene.layers.single().node["fillVideo"] == sourceUri && System.currentTimeMillis() < until) Thread.sleep(50)
            val kept = state.scene.layers.single().node["fillVideo"]!!
            assertTrue("the clip now uses the project's own copy: $kept", app.store.inMediaFolder(kept))
            assertNotNull(state.scene.media(kept))
            assertEquals(null, state.scene.media(sourceUri))
            assertEquals(source.length(), File(java.net.URI(kept)).length())
            state.undo()
            assertTrue(state.scene.layers.isEmpty())
            state.redo()
            assertEquals("redo brings back the copy, not the original", kept, state.scene.layers.single().node["fillVideo"])
            assertFalse(state.copying.contains(sourceUri))
        } finally {
            copies.cancel()
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }
}
