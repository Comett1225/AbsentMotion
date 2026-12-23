package app.absentmotion.pc

import app.absentmotion.desk.DeskOs
import app.absentmotion.export.moveWaiting
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DeskExportMoveTest {
    @Test fun aFinishedExportIsCopiedWhenWindowsRefusesTheRename() {
        assumeTrue(DeskOs.windows)
        val dir = File("build/export-move").also { it.deleteRecursively(); it.mkdirs() }
        val part = File(dir, ".export-1.part").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val target = File(dir, "Video.mp4")
        val holder = ProcessBuilder("powershell", "-NoProfile", "-Command",
            "\$f = [IO.File]::Open('${part.absolutePath}', 'Open', 'Read', 'Read'); Start-Sleep 20; \$f.Close()").start()
        try {
            Thread.sleep(3000)
            moveWaiting(part, target)
            assertArrayEquals(ByteArray(4096) { it.toByte() }, target.readBytes())
        } finally {
            holder.destroyForcibly()
        }
    }
}
