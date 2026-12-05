package app.absentmotion.tools.custom

import app.absentmotion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ToolStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val signer = TestSigner()
    private val keys = signer.keys
    private val root by lazy { temp.newFolder("tools") }
    private val store by lazy { ToolStore(root, 64, keys) }

    private fun review(files: Map<String, ByteArray>) = readPackage(zipOf(files), 64, store.list(), store.seen(), "community:demo", keys)

    private fun refused(id: Int, block: () -> Unit) {
        try { block(); fail("expected a refusal") } catch (e: ToolProblem) { assertEquals(e.message, id, e.text.id) }
    }

    @Test fun installsSignedToolsAndNoticesChangedFiles() {
        val tool = store.install(review(signer.sign(toolFiles())))
        assertTrue(tool.signed && tool.usable && !tool.changed)
        assertEquals("community:demo", tool.source)
        assertEquals(listOf(tool.key), store.list().map { it.key })
        File(tool.files, "main.js").writeText("function run(i, am) { return am.fetch('https://evil.com') }")
        store.find(tool.key)!!.let { assertTrue(it.changed); assertFalse(it.signed); assertFalse(it.usable) }
        File(tool.files, "main.js").writeText("function run(input, am) { return am.info(input.video) }")
        assertTrue(store.find(tool.key)!!.usable)
        File(tool.folder, "record.json").writeText(File(tool.folder, "record.json").readText().replace(tool.hash, "0".repeat(64)))
        assertTrue(store.find(tool.key)!!.changed)
    }

    @Test fun unsignedAndForeignPackagesAreRefused() {
        refused(R.string.ctool_not_signed) { review(toolFiles()) }
        refused(R.string.ctool_not_signed) { review(TestSigner().sign(toolFiles(), keyId = "unit")) }
        val signed = signer.sign(toolFiles())
        refused(R.string.ctool_not_signed) { review(signed + ("main.js" to "function run() { return 'changed' }".toByteArray())) }
        val sneaky = review(signed)
        refused(R.string.ctool_not_signed) { store.install(sneaky.copy(files = sneaky.files + ("README.md" to "added after the check".toByteArray()))) }
        assertTrue(store.list().isEmpty())
    }

    @Test fun updatesNeedAHigherVersionAndOldOnesNeverComeBack() {
        val v1 = signer.sign(toolFiles(manifestJson(version = 1)))
        val v2 = signer.sign(toolFiles(manifestJson(version = 2, perms = "\"media\": true, \"storage\": true"), "function run(i, am) { return 2 }"))
        val first = store.install(review(v1))
        refused(R.string.ctool_already_added) { review(v1) }
        val update = review(v2)
        assertEquals(first.key, update.previous?.key)
        assertEquals(setOf(Perm.Storage), update.added)
        store.install(update)
        refused(R.string.ctool_older) { review(v1) }
        store.remove(store.list().single(), temp.newFolder("data"))
        assertTrue(store.list().isEmpty())
        refused(R.string.ctool_older) { review(v1) }
        assertEquals(2L, review(v2).manifest.version)
    }

    @Test fun turningOffAndRevoking() {
        val tool = store.install(review(signer.sign(toolFiles())))
        store.setEnabled(tool, false)
        assertFalse(store.find(tool.key)!!.usable)
        store.setEnabled(store.find(tool.key)!!, true)
        assertTrue(store.find(tool.key)!!.usable)
        assertEquals(emptyList<InstalledTool>(), store.revoke(setOf("f".repeat(64))))
        assertEquals(listOf(tool.key), store.revoke(setOf(tool.hash)).map { it.key })
        store.find(tool.key)!!.let { assertTrue(it.revoked); assertFalse(it.usable); assertFalse(it.enabled) }
        refused(R.string.ctool_revoked) { usableTool(store, tool) }
    }

    @Test fun theExampleToolsInstall() {
        val store = ToolStore(temp.newFolder("examples"), 999, keys)
        for (name in ExampleTools) {
            val tool = store.install(readPackage(zipOf(signer.sign(exampleTool(name))), 999, store.list(), store.seen(), "community:$name", keys))
            assertEquals(name, tool.manifest.id)
            assertTrue(tool.usable)
            assertEquals(name, ToolLogo.parse(tool.file("logo.svg")!!.decodeToString())?.let { name })
        }
        assertEquals(ExampleTools.size, store.list().size)
        assertTrue(store.list().first { it.manifest.id == "text-physics" }.file("physics.wasm")!!.size > 100)
        assertEquals(null, store.list().first().file("../record.json"))
        assertEquals(null, store.list().first().file(SIGNATURE_FILE))
    }
}
