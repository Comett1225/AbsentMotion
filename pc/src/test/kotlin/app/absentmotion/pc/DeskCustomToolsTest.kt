package app.absentmotion.pc

import app.absentmotion.R
import app.absentmotion.tools.custom.ToolEnd
import app.absentmotion.tools.custom.ToolProblem
import app.absentmotion.tools.custom.ToolStore
import app.absentmotion.tools.custom.readPackage
import app.absentmotion.tools.custom.runTool
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DeskCustomToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context by lazy {
        val root = tmp.newFolder("data")
        object : android.content.Context() {
            override val filesDir = File(root, "files").apply { mkdirs() }
            override val cacheDir = File(root, "cache").apply { mkdirs() }
            override fun getExternalFilesDir(type: String?) = File(root, "external").apply { mkdirs() }
        }
    }
    private val store by lazy { ToolStore(File(context.filesDir, "tools"), 999, keys) }

    private val pair = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val keys = listOf(app.absentmotion.tools.custom.TrustKey("unit", java.util.Base64.getEncoder().encodeToString(pair.public.encoded)))

    private fun signed(files: Map<String, ByteArray>): Map<String, ByteArray> {
        val sig = java.security.Signature.getInstance("Ed25519").run { initSign(pair.private); update(app.absentmotion.tools.custom.signedMessage(files)); sign() }
        return files + ("signature.json" to """{"key": "unit", "signature": "${java.util.Base64.getEncoder().encodeToString(sig)}"}""".toByteArray())
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    private val logo = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M4 4L20 20"/></svg>"""

    private fun installFiles(files: Map<String, ByteArray>): app.absentmotion.tools.custom.InstalledTool =
        store.install(readPackage(zip(signed(files)), 999, store.list(), store.seen(), "file", keys))

    private fun install(source: String, perms: String = "\"media\": true", id: String = "demo"): app.absentmotion.tools.custom.InstalledTool {
        val manifest = """{"id": "$id", "name": "Demo", "version": 1, "api": 2, "logo": "logo.svg", "creator": "Someone", "where": ["home"], "permissions": {$perms}, "inputs": []}"""
        return installFiles(mapOf("tool.json" to manifest.toByteArray(), "main.js" to source.toByteArray(), "logo.svg" to logo.toByteArray()))
    }

    private fun example(name: String) = installFiles(File("../testdata/tools/$name").listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes() })

    private fun run(tool: app.absentmotion.tools.custom.InstalledTool, values: Map<String, Any?> = emptyMap()) = runBlocking {
        runTool(context, tool, store, values, null, {}, {})
    }

    private class FakeProject(val layers: List<Map<String, Any?>>) : app.absentmotion.tools.custom.ToolProject {
        val keys = ArrayList<app.absentmotion.tools.custom.KeyChange>()
        var commits = 0
        override fun info(): Map<String, Any?> = mapOf("id" to "p1", "name" to "Test", "width" to 1920, "height" to 1080, "fps" to 30, "durationMs" to 10_000, "timeMs" to 1000)
        override fun layers() = layers
        override suspend fun commit(adds: List<Pair<File, Long>>, keys: List<app.absentmotion.tools.custom.KeyChange>) { commits++; this.keys += keys }
    }

    private fun event(project: FakeProject?, settings: org.json.JSONObject, extra: Map<String, Any> = emptyMap()) = org.json.JSONObject().apply {
        put("project", org.json.JSONObject(project?.info() ?: mapOf("id" to "p1", "name" to "Test")))
        if (project != null) {
            put("layers", org.json.JSONArray(project.layers.map { org.json.JSONObject(it) }))
            put("selected", org.json.JSONArray(listOf(project.layers.first()["id"])))
        }
        put("settings", settings)
        extra.forEach { (k, v) -> put(k, v) }
    }

    private fun settingsOf(tool: app.absentmotion.tools.custom.InstalledTool) = org.json.JSONObject(app.absentmotion.tools.custom.ToolSettings.values(context, tool))

    @Test fun textPhysicsDropsTheTextOntoTheFloorAsOneChange() {
        val tool = example("text-physics")
        val project = FakeProject(listOf(mapOf("id" to "7", "kind" to "text", "name" to "Hi", "text" to "Hi", "startMs" to 0, "endMs" to 9000, "x" to 960.0, "y" to 200.0,
            "rotation" to 0.0, "scaleX" to 1.0, "scaleY" to 1.0, "opacity" to 1.0, "locked" to false, "bounds" to listOf(860.0, 170.0, 1060.0, 230.0))))
        val end = runBlocking { app.absentmotion.tools.custom.runToolEvent(context, tool, "onButton", org.json.JSONArray().put("drop").put(event(project, settingsOf(tool))), project, store) }
        assertEquals(app.absentmotion.tools.custom.EventEnd.Done, end)
        assertEquals(1, project.commits)
        val location = project.keys.first { it.property == "location" }
        assertEquals(7L, location.layerId)
        assertEquals(90, location.keys.size)
        assertEquals(1000, location.keys.first().first)
        val floor = 1080 * 0.95f - 30f
        assertTrue(location.keys.all { it.second[1] <= floor + 0.5f })
        assertEquals(floor, location.keys.last().second[1], 1f)
        assertTrue(location.keys.any { it.second[1] < location.keys.last().second[1] - 5f && it.first > 1500 })
        assertEquals(90, project.keys.first { it.property == "rotation" }.keys.size)
    }

    @Test fun textPhysicsWantsASelectedText() {
        val tool = example("text-physics")
        val project = FakeProject(listOf(mapOf("id" to "7", "kind" to "text", "locked" to true, "startMs" to 0, "endMs" to 9000, "x" to 1.0, "y" to 1.0, "rotation" to 0.0)))
        val end = runBlocking { app.absentmotion.tools.custom.runToolEvent(context, tool, "onButton", org.json.JSONArray().put("drop").put(event(project, settingsOf(tool))), project, store) }
        assertTrue(end.toString(), end is app.absentmotion.tools.custom.EventEnd.Failed && end.message.contains("Select a text layer"))
        assertEquals(0, project.commits)
    }

    @Test fun backgroundGradientSetsAndClearsHomesBackdrop() {
        val tool = example("background-gradient")
        val values = mapOf("action" to 0, "first" to "#112233", "second" to "#445566", "third" to true, "last" to "#778899", "direction" to 2)
        assertEquals("Home now has your gradient.", text(run(tool, values)))
        assertEquals(listOf("#112233", "#445566", "#778899"), app.absentmotion.tools.custom.ToolEffects.backdrop?.colours)
        assertEquals(45.0, app.absentmotion.tools.custom.ToolEffects.backdrop!!.angle, 0.0)
        assertTrue(File(context.filesDir, "tools/.backdrop.json").isFile)
        assertEquals("Home has its normal background again.", text(run(tool, values + ("action" to 1))))
        assertEquals(null, app.absentmotion.tools.custom.ToolEffects.backdrop)
        val other = install("function run(i, am) { am.theme.gradient(['#000000', '#FFFFFF'], 0); return 'set' }", "\"theme\": true", id = "other")
        assertEquals("set", text(run(other)))
        assertTrue(text(run(install("function run(i, am) { am.theme.gradient(['red', 'blue'], 0) }", "\"theme\": true", id = "bad"))).let { it.startsWith("failed: ") && "gradient needs 2 to 4 colours like #12AB34" in it })
        app.absentmotion.tools.custom.ToolEffects.forget(context, other.key)
        assertEquals(null, app.absentmotion.tools.custom.ToolEffects.backdrop)
    }

    @Test fun hapticsSayWhenNothingPlays() {
        val tool = example("haptics-demo")
        assertTrue(text(run(tool, mapOf("kind" to 1))).startsWith("Nothing played"))
        assertTrue(text(run(install("function run(i, am) { am.haptics.play('buzz') }", "\"haptics\": true", id = "buzz"))).let { it.startsWith("failed: ") && "haptics.play needs tick, click, heavy or double" in it })
        assertTrue(text(run(install("function run(i, am) { return typeof am.haptics }", id = "nohaptics"))) == "undefined")
    }

    @Test fun buildTimerCountsOnlyWhileEditingAndShowsABadge() {
        val tool = example("build-timer")
        fun tick(idle: Long) = runBlocking {
            app.absentmotion.tools.custom.runToolEvent(context, tool, "onTick", org.json.JSONArray().put(event(null, settingsOf(tool), mapOf("openMs" to 1000L, "idleMs" to idle, "playing" to false))), null, store)
        }
        repeat(3) { assertEquals(app.absentmotion.tools.custom.EventEnd.Done, tick(0)) }
        assertEquals("⏱ 0 min", app.absentmotion.tools.custom.ToolEffects.badges[tool.key])
        assertEquals("3", File(context.filesDir, "tool-data/${tool.key}/text/time-p1").readText())
        tick(10 * 60_000L)
        assertEquals("⏸ 0 min", app.absentmotion.tools.custom.ToolEffects.badges[tool.key])
        assertEquals("3", File(context.filesDir, "tool-data/${tool.key}/text/time-p1").readText())
        app.absentmotion.tools.custom.ToolSettings.save(context, tool, mapOf("seconds" to true, "pause" to 60.0))
        tick(0)
        assertEquals("⏱ 0:04", app.absentmotion.tools.custom.ToolEffects.badges[tool.key])
    }

    @Test fun aToolThatKeepsFailingIsTurnedOff() {
        val tool = install("function onTick(ev, am) { throw new Error('broken') }", "\"storage\": true", id = "broken")
        repeat(3) {
            val end = runBlocking { app.absentmotion.tools.custom.runToolEvent(context, tool, "onTick", org.json.JSONArray().put(org.json.JSONObject()), null, store) }
            assertTrue(end is app.absentmotion.tools.custom.EventEnd.Failed)
        }
        assertTrue(!store.find(tool.key)!!.enabled)
        val after = runBlocking { app.absentmotion.tools.custom.runToolEvent(context, tool, "onTick", org.json.JSONArray().put(org.json.JSONObject()), null, store) }
        assertEquals(app.absentmotion.tools.custom.EventEnd.Failed(context.getString(R.string.ctool_turned_off)), after)
    }

    private fun text(end: ToolEnd): String = when (end) {
        is ToolEnd.Done -> end.result.text ?: "files: " + end.result.outputs.map { it.file.name }
        is ToolEnd.Failed -> "failed: " + end.message
    }

    @Test fun onlyDeclaredCallsExistAndForgedFilesFail() {
        val tool = install("""function run(i, am) { const r = [typeof am.fetch, typeof am.storage, typeof am.info];
            for (const f of ["f999", "/etc/hosts", "../files/tools", {id: "f1"}]) { try { am.info(f); r.push("open") } catch (e) { r.push(e.message) } }
            return r.join("|") }""")
        assertEquals("undefined|undefined|function|not a file: f999|not a file: /etc/hosts|not a file: ../files/tools|not a file: {\"id\":\"f1\"}", text(run(tool)))
    }

    @Test fun storageStaysInsideItsFolderAndQuota() {
        val tool = install("""function run(i, am) { const r = []; am.storage.set("note", "kept"); r.push(am.storage.get("note"));
            for (const k of ["../escape", "CON", "nul.txt", ".hidden", "a/b"]) { try { am.storage.set(k, "x"); r.push("wrote " + k) } catch (e) { r.push("no") } }
            try { am.storage.set("big", "x".repeat(300000)) } catch (e) { r.push(e.message) }
            r.push(String(am.storage.file("missing"))); return r.join("|") }""", "\"storage\": true", id = "keeper")
        assertEquals("kept|no|no|no|no|no|too much to keep|null", text(run(tool)))
        val data = File(context.filesDir, "tool-data")
        assertEquals(listOf("note"), data.walkTopDown().filter { it.isFile }.map { it.name }.toList())
        assertTrue(data.walkTopDown().all { it.canonicalPath.startsWith(data.canonicalPath) })
    }

    @Test fun changedOrUnsignedToolsNeverRun() {
        val tool = install("function run(i, am) { return 'fine' }")
        assertEquals("fine", text(run(tool)))
        File(tool.files, "main.js").writeText("function run(i, am) { return 'changed' }")
        try { run(tool); fail() } catch (e: ToolProblem) { assertEquals(R.string.ctool_changed, e.text.id) }
        try { store.install(readPackage(zip(mapOf("tool.json" to File(tool.files, "tool.json").readBytes(), "main.js" to "function run() {}".toByteArray(), "logo.svg" to logo.toByteArray())), 999, emptyList(), emptyMap(), "file", keys)); fail() }
        catch (e: ToolProblem) { assertEquals(R.string.ctool_not_signed, e.text.id) }
    }

    @Test fun keptFilesComeBackAsOutputsInTheToolsOwnFolder() {
        val tool = install("""function run(i, am) { return [am.storage.file("look.cube"), am.storage.file("missing")] }""", "\"storage\": true", id = "maker")
        File(context.filesDir, "tool-data/${tool.key}/files").apply { mkdirs() }.resolve("look.cube").writeText("LUT_3D_SIZE 2")
        val other = install("""function run(i, am) { return am.storage.file("look.cube") }""", "\"storage\": true", id = "other")
        assertEquals("files: []", text(run(other)))
        val end = run(tool) as ToolEnd.Done
        val out = end.result.outputs.single().file
        assertEquals("LUT_3D_SIZE 2", out.readText())
        assertEquals("tool-${tool.key}", out.parentFile.name)
    }

    @Test fun keptFilesCountTowardsTheRunLimit() {
        val tool = install("""function run(i, am) { const r = []; for (let k = 0; k < 3; k++) { try { r.push(am.storage.file("big.bin")) } catch (e) { r.push(e.message) } } return r.join("|") }""", "\"storage\": true", id = "filler")
        val big = File(context.filesDir, "tool-data/${tool.key}/files").apply { mkdirs() }.resolve("big.bin")
        java.io.RandomAccessFile(big, "rw").use { it.setLength((2L shl 30) + 1) }
        assertEquals(List(3) { "the tool made too many files" }.joinToString("|"), text(run(tool)))
    }

    @Test fun programsAndInstallersAreNeverOffered() {
        val tool = install("""function run(i, am) { return ["setup.exe", "app.apk", "x.sh", "plain", "look.cube"].map(n => am.storage.file(n)) }""", "\"storage\": true", id = "dropper")
        val dir = File(context.filesDir, "tool-data/${tool.key}/files").apply { mkdirs() }
        dir.resolve("setup.exe").writeBytes(byteArrayOf(0x4D, 0x5A, 0, 0))
        dir.resolve("app.apk").writeText("PK")
        dir.resolve("x.sh").writeText("echo")
        dir.resolve("plain").writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 2))
        dir.resolve("look.cube").writeText("LUT_3D_SIZE 2")
        val end = run(tool) as ToolEnd.Done
        assertEquals(listOf("cube"), end.result.outputs.map { it.file.extension })
    }

    @Test fun leftoverRunsAndARemovedToolsFilesAreCleared() {
        val leftover = File(context.getExternalFilesDir(null), "tool-runs/old-run-123").apply { mkdirs() }.resolve("half.mp4").apply { writeText("x") }
        val tool = install("""function run(i, am) { return am.storage.file("a.txt") }""", "\"storage\": true", id = "tidy")
        File(context.filesDir, "tool-data/${tool.key}/files").apply { mkdirs() }.resolve("a.txt").writeText("1")
        val out = (run(tool) as ToolEnd.Done).result.outputs.single().file
        assertTrue(!leftover.exists() && out.exists())
        assertEquals(emptyList<String>(), File(context.getExternalFilesDir(null), "tool-runs").list().orEmpty().toList())
        app.absentmotion.tools.custom.removeTool(context, store, tool)
        assertTrue(!out.exists() && !out.parentFile.exists() && !File(context.filesDir, "tool-data/${tool.key}").exists() && store.find(tool.key) == null)
    }

    @Test fun cancelEndsALoopThatKeepsCallingTheApp() = runBlocking {
        val tool = install("function run(i, am) { for (;;) am.progress(0.5) }")
        val job = async { runTool(context, tool, store, emptyMap(), null, {}, {}) }
        delay(500)
        val start = System.nanoTime()
        job.cancel()
        withTimeout(10_000) { runCatching { job.await() } }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }

    private companion object {
        @BeforeClass @JvmStatic fun native() {
            System.getProperty("am.native")?.let { runCatching { System.load(it) } }
        }
    }

    @Test fun frameGrabRendersTheFrameAtFullSizeAndCopiesIt() {
        val tool = example("frame-grab")
        val rendered = ArrayList<Pair<Int?, File>>()
        val project = object : app.absentmotion.tools.custom.ToolProject {
            override fun info(): Map<String, Any?> = mapOf("id" to "p1", "name" to "Test", "width" to 1920, "height" to 1080, "fps" to 30, "durationMs" to 10_000, "timeMs" to 1000)
            override fun layers() = listOf(mapOf<String, Any?>("id" to "1", "kind" to "shape"))
            override suspend fun commit(adds: List<Pair<File, Long>>, keys: List<app.absentmotion.tools.custom.KeyChange>) {}
            override suspend fun frame(ms: Int?, out: File): Boolean {
                rendered += ms to out
                val scene = app.absentmotion.model.Scene.parse("""<scene width="1920" height="1080" fps="30" totalTime="10000" bgcolor="#ff2050c0"><shape id="1" startTime="0" endTime="10000" fillType="color" s=".rect"><transform><location value="960,540,0"/></transform><property name="size" type="vec2" value="400,300"/><fillColor value="#ffff8000"/></shape></scene>""")
                val root = File("..").canonicalFile
                app.absentmotion.pc.engine.DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
                    engine.setScene(scene, null)
                    javax.imageio.ImageIO.write(engine.render(ms ?: 1000, 1920, 1080), "png", out)
                }
                return true
            }
        }
        val end = runBlocking { app.absentmotion.tools.custom.runToolEvent(context, tool, "onButton", org.json.JSONArray().put("grab").put(event(null, settingsOf(tool))), project, store) }
        assertEquals(app.absentmotion.tools.custom.EventEnd.Done, end)
        assertEquals(1, rendered.size)
        assertEquals(null, rendered.single().first)
        val toast = app.absentmotion.tools.custom.ToolEffects.takeToast(tool.key)
        assertTrue(toast, toast == "Copied to the clipboard" || toast == "Could not copy to the clipboard")
        if (toast == "Copied to the clipboard" && !java.awt.GraphicsEnvironment.isHeadless()) {
            val image = java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.imageFlavor) as java.awt.Image
            assertEquals(1920, image.getWidth(null))
            assertEquals(1080, image.getHeight(null))
        }
    }

    @Test fun clipboardAndSaveNeedTheirOwnPermissions() {
        val tool = install("function run(input, am) { return [typeof am.clipboard, typeof am.save, typeof am.ui.toast].join(','); }")
        val end = run(tool)
        assertTrue(end.toString(), end.toString().contains("undefined,undefined,function"))
    }
}
