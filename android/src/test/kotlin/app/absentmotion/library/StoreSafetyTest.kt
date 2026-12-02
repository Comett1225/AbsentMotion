package app.absentmotion.library

import app.absentmotion.R
import app.absentmotion.export.writeProjectPackage
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.mediaUris
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

class StoreSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun picture(store: ProjectStore, id: String, name: String, title: String = name): Scene {
        val uri = store.mediaDir(id).apply { mkdirs() }.resolve(name).apply { writeText("pixels of $name") }.toURI().toString()
        return Scene(XmlNode("scene", linkedMapOf("width" to "10", "height" to "10", "title" to title),
            listOf(XmlNode("shape", linkedMapOf("id" to "1", "fillType" to "media", "fillImage" to uri)))))
            .withMedia(MediaDeclaration(XmlNode("media", linkedMapOf("uri" to uri, "filename" to name))))
    }

    private fun bigScene(own: Boolean): Scene {
        val attrs = linkedMapOf("width" to "10", "height" to "10", "title" to "Big")
        if (own) attrs["am"] = "app.absentmotion"
        return Scene(XmlNode("scene", attrs, listOf(XmlNode("text", linkedMapOf("id" to "1", "label" to "x".repeat(17 shl 20))))))
    }

    @Test fun aProjectLargerThanTheForeignLimitComesBackFromItsOwnPackageAndXml() = runBlocking {
        val root = tmp.newFolder("files")
        val store = ProjectStore(root)
        val importer = Importer(store, access = MediaAccess.forPhone(root))
        val own = bigScene(own = true)
        val packed = ByteArrayOutputStream().also { writeProjectPackage(own, own.toXml(), it, MediaAccess.forPhone(root), { null }) {} }.toByteArray()
        val fromPackage = importer.import { ByteArrayInputStream(packed) }.single()
        assertEquals(17 shl 20, store.load(fromPackage.id)!!.layers.single().node["label"]!!.length)
        val fromXml = importer.import { own.toXml().byteInputStream() }.single()
        assertEquals(17 shl 20, store.load(fromXml.id)!!.layers.single().node["label"]!!.length)
        try {
            importer.import { bigScene(own = false).toXml().byteInputStream() }
            fail()
        } catch (e: ImportFailed) {
            assertEquals(R.string.library_err_xml_large, e.text.id)
        }
    }

    @Test fun theStorageSweepKeepsMediaThatOnlyTheClipboardStillUses() {
        val files = tmp.newFolder("files")
        val store = ProjectStore(files)
        val id = store.create(Scene(XmlNode("scene", linkedMapOf("width" to "10", "height" to "10"))))
        val copied = store.mediaDir(id).apply { mkdirs() }.resolve("copied.png").apply { writeText("x") }
        val unused = store.mediaDir(id).resolve("unused.png").apply { writeText("y") }
        listOf(copied, unused, store.mediaDir(id)).forEach { it.setLastModified(System.currentTimeMillis() - 3 * StaleTempMs) }
        File(files, "projects/$id.xml").delete()
        app.absentmotion.editor.EffectClipboard.copy(listOf(XmlNode("effect", children = listOf(XmlNode("ai", linkedMapOf("original" to copied.toURI().toString()))))), setOf(0))
        try {
            sweepStorage(files, emptyList())
            assertTrue(copied.exists())
            assertFalse(unused.exists())
        } finally {
            app.absentmotion.editor.EffectClipboard.copy(listOf(XmlNode("effect")), setOf(0))
        }
    }

    @Test fun aBackedUpFileThatIsNotAFontIsNotRestoredAndTheRestStillIs() {
        val oldRoot = tmp.newFolder("old")
        val old = ProjectStore(oldRoot)
        val id = old.newId()
        old.save(id, picture(old, id, "photo.png", "Kept"))
        val font = File(app.absentmotion.TestData.project, "shared/assets/fonts/AbrilFatface/AbrilFatface-Regular.ttf").readBytes()
        File(oldRoot, "fonts/imported/good.ttf").apply { parentFile.mkdirs(); writeBytes(font) }
        File(oldRoot, "fonts/imported/bad.ttf").writeBytes(ByteArray(5000) { (it * 31).toByte() })
        val bytes = ByteArrayOutputStream().also { Backup.write(oldRoot, it, true) }.toByteArray()
        val root = tmp.newFolder("new")
        val store = ProjectStore(root)
        assertEquals(1, Backup.restore(store, root, ByteArrayInputStream(bytes)).added)
        assertEquals("Kept", store.load(id)!!.title)
        assertArrayEquals(font, File(root, "fonts/imported/good.ttf").readBytes())
        assertFalse(File(root, "fonts/imported/bad.ttf").exists())
    }

    @Test fun aReplaceThatCannotSaveLeavesBothProjectsWholeAndTheArrivalIsRemoved() {
        val root = tmp.newFolder("files")
        val store = ProjectStore(root)
        val target = store.create(Scene(XmlNode("scene", linkedMapOf("width" to "10", "height" to "10", "title" to "Old"))))
        val before = store.text(target)
        val incoming = store.newId()
        store.save(incoming, picture(store, incoming, "pic.png", "New"))
        val blocker = File(root, "projects/$target.xml.tmp").apply { mkdirs() }
        try {
            store.replaceWith(target, incoming)
            fail()
        } catch (e: IOException) {
        }
        assertEquals(before, store.text(target))
        val uri = store.load(incoming)!!.node.mediaUris().single()
        assertEquals("pixels of pic.png", File(java.net.URI(uri)).readText())
        blocker.mkdirs()
        val sender = Peer("phone", "Phone", computer = false, sends = true)
        try {
            arrive(store, SentProjects(File(root, "sent.json")), incoming, Arrival(Arrival.Replace, target), sender, Offer("New", 1, 1, "p1"))
            fail()
        } catch (e: IOException) {
        }
        assertFalse(store.exists(incoming))
        assertFalse(File(java.net.URI(uri)).exists())
        assertEquals(before, store.text(target))
    }

    @Test fun deletingSeveralProjectsAtOnceKeepsWhatAnotherProjectStillUses() {
        val store = ProjectStore(tmp.newFolder("files"))
        val ids = List(3) { store.newId().also { id -> store.save(id, picture(store, id, "own-$it.png")) } }
        val shared = store.load(ids[0])!!.node.mediaUris().single()
        val other = store.create(Scene(XmlNode("scene", linkedMapOf("width" to "10", "height" to "10"),
            listOf(XmlNode("shape", linkedMapOf("id" to "1", "fillType" to "media", "fillImage" to shared))))))
        store.delete(ids)
        assertEquals(listOf(other), store.list().map { it.id })
        assertTrue(File(java.net.URI(shared)).exists())
        assertFalse(store.mediaDir(ids[1]).exists())
        assertFalse(store.mediaDir(ids[2]).exists())
        store.delete(listOf(other))
        assertFalse(File(java.net.URI(shared)).exists())
    }

    @Test fun anAtomicSaveRetriesWhileTheTargetIsBrieflyInTheWay() {
        val dir = tmp.newFolder("files")
        val target = File(dir, "a.xml")
        fun blocked() = File(target, "held").apply { parentFile.mkdirs(); writeText("x") }
        val temp = File(dir, "a.xml.tmp")
        blocked()
        temp.writeText("new")
        try {
            replaceAtomically(temp, target, tries = 1)
            fail()
        } catch (e: java.nio.file.FileSystemException) {
        }
        val freed = thread { Thread.sleep(20); target.deleteRecursively() }
        replaceAtomically(temp, target, tries = 4)
        freed.join()
        assertEquals("new", target.readText())
    }
}
