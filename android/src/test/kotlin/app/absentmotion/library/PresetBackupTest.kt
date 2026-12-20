package app.absentmotion.library

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PresetBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun preset(title: String) = Scene(XmlNode("scene", linkedMapOf("title" to title, "width" to "10", "height" to "10", "type" to "preset"),
        listOf(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "1000", "fillType" to "color")))))

    @Test fun presetsBackUpOnTheirOwnAndLoadBackWithoutDuplicates() {
        val oldRoot = tmp.newFolder("old")
        val old = ProjectStore(oldRoot)
        old.create(Scene(XmlNode("scene", linkedMapOf("title" to "A project", "width" to "10", "height" to "10"))))
        PresetStore(File(oldRoot, "presets")).apply { save(preset("Glow")); save(preset("Shake")) }
        File(oldRoot, "media/preset-x").apply { mkdirs() }.resolve("pic.png").writeText("pixels")
        val file = tmp.newFile("presets.absbackup")
        file.outputStream().use { Backup.writePresets(oldRoot, it) }
        assertTrue(Backup.isBackup(file))
        val names = java.util.zip.ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }
        assertTrue(names.none { it.startsWith("projects/") })
        assertTrue("media/preset-x/pic.png" in names)

        val newRoot = tmp.newFolder("new")
        val fresh = ProjectStore(newRoot)
        assertEquals(2, Backup.restorePresets(fresh, newRoot, file))
        assertEquals(setOf("Glow", "Shake"), PresetStore(File(newRoot, "presets")).list().map { it.title }.toSet())
        assertEquals("pixels", File(newRoot, "media/preset-x/pic.png").readText())
        assertEquals(0, Backup.restorePresets(fresh, newRoot, file))
        assertEquals(0, fresh.list().size)

        val full = tmp.newFile("full.absbackup")
        full.outputStream().use { Backup.write(oldRoot, it, includeMedia = true) }
        val other = tmp.newFolder("other")
        val third = ProjectStore(other)
        assertEquals(2, Backup.restorePresets(third, other, full))
        assertEquals(0, third.list().size)
    }

    @Test fun restorePresetsRejectsDecompressionBomb() {
        val bomb = tmp.newFile("bomb.absbackup")
        java.util.zip.ZipOutputStream(bomb.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("absentmotion-backup.txt"))
            zip.write("AbsentMotion backup 1\n\n\n".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("presets/huge.xml"))
            val zeros = ByteArray(1 shl 16)
            repeat(1200) { zip.write(zeros) }
            zip.closeEntry()
        }
        val root = tmp.newFolder("bomb-root")
        val store = ProjectStore(root)
        val err = runCatching { Backup.restorePresets(store, root, bomb) }.exceptionOrNull()
        assertTrue(err is ImportFailed)
    }
}
