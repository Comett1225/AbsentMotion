package app.absentmotion.tools.custom

import app.absentmotion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ToolPackageTest {
    private val manifest = manifestJson().toByteArray()
    private val source = "function run(input, am) { return null }".toByteArray()

    private fun refused(id: Int, zip: () -> ByteArray) {
        try {
            unzipTool(zip())
            fail("expected a refusal")
        } catch (e: ToolProblem) {
            assertEquals(e.message, id, e.text.id)
        }
    }

    private val logo = LOGO.toByteArray()

    private fun entries(vararg extra: RawEntry) = listOf(RawEntry("tool.json", manifest), RawEntry("main.js", source), RawEntry("logo.svg", logo)) + extra

    @Test fun unpacksAPlainTool() {
        val files = unzipTool(zipOf(toolFiles() + ("physics.wasm" to byteArrayOf(0, 97, 115, 109, 1, 0, 0, 0))))
        assertEquals(setOf("tool.json", "main.js", "logo.svg", "physics.wasm"), files.keys)
        for (name in ExampleTools) assertEquals(name, parseManifest(exampleTool(name).getValue("tool.json").decodeToString(), 999).id)
    }

    @Test fun wasmFilesAreLimited() {
        refused(R.string.ctool_extra_file) { rawZip(entries(RawEntry("x.wasm.js", source))) }
        refused(R.string.ctool_too_big) { rawZip(entries(*Array(MAX_WASM_FILES + 1) { RawEntry("m$it.wasm", ByteArray(8)) })) }
        refused(R.string.ctool_too_big) { rawZip(entries(RawEntry("big.wasm", ByteArray(MAX_WASM_BYTES + 1), deflate = true))) }
    }

    @Test fun refusesPathTricks() {
        for (name in listOf("../main.js", "/main.js", "tools/main.js", "..\\main.js", "C:main.js", ".main.js", "main.js/", "", "a/../../x")) {
            refused(R.string.ctool_bad_name) { rawZip(entries(RawEntry(name, source))) }
        }
    }

    @Test fun refusesLinksAndSpecialFiles() {
        refused(R.string.ctool_link) { rawZip(listOf(RawEntry("tool.json", manifest), RawEntry("main.js", "/data/data/app.absentmotion/shared_prefs/settings.xml".toByteArray(), mode = 0xA1FF), RawEntry("logo.svg", logo))) }
        refused(R.string.ctool_bad_name) { rawZip(listOf(RawEntry("tool.json", manifest), RawEntry("main.js", source, mode = 0x2000), RawEntry("logo.svg", logo))) }
    }

    @Test fun refusesDuplicatesAndExtraFiles() {
        refused(R.string.ctool_duplicate) { rawZip(entries(RawEntry("main.js", "function run() { return 'second' }".toByteArray()))) }
        refused(R.string.ctool_extra_file) { rawZip(entries(RawEntry("libevil.so", ByteArray(16)))) }
        refused(R.string.ctool_extra_file) { rawZip(entries(RawEntry("helper.js", source))) }
        refused(R.string.ctool_extra_file) { rawZip(entries(RawEntry("Main.js", source))) }
    }

    @Test fun refusesBombsAndLies() {
        val big = ByteArray(5 shl 20)
        refused(R.string.ctool_bad_zip) { rawZip(entries(RawEntry("README.md", big, deflate = true))) }
        refused(R.string.ctool_bad_zip) { rawZip(entries(RawEntry("README.md", ByteArray(200_000), deflate = true, declaredSize = 100))) }
        refused(R.string.ctool_bad_zip) { rawZip(entries(RawEntry("README.md", ByteArray(100), declaredSize = 50))) }
        refused(R.string.ctool_too_big) { rawZip(entries(RawEntry("README.md", ByteArray(MAX_UNPACKED_BYTES - 10), deflate = true))) }
        refused(R.string.ctool_bad_zip) { rawZip(entries(RawEntry("README.md", "x".toByteArray(), localName = "main.js"))) }
        refused(R.string.ctool_bad_zip) { rawZip(entries(RawEntry("README.md", "x".toByteArray(), flags = 1))) }
        refused(R.string.ctool_bad_zip) { rawZip(List(MAX_FILES + 1) { RawEntry("README.md", source) }) }
        refused(R.string.ctool_bad_zip) { ByteArray(MAX_PACKAGE_BYTES + 1) }
        refused(R.string.ctool_bad_zip) { "PK not really".toByteArray() }
        refused(R.string.ctool_bad_zip) { rawZip(entries()).let { it.copyOf(it.size - 3) } }
    }

    @Test fun needsBothFilesAndAReadableSize() {
        refused(R.string.ctool_missing_file) { rawZip(listOf(RawEntry("tool.json", manifest))) }
        refused(R.string.ctool_missing_file) { rawZip(listOf(RawEntry("tool.json", manifest), RawEntry("main.js", source))) }
        refused(R.string.ctool_too_big) { rawZip(listOf(RawEntry("tool.json", manifest), RawEntry("main.js", ByteArray(MAX_SOURCE_BYTES + 1) { 32 }, deflate = true), RawEntry("logo.svg", logo))) }
    }

    @Test fun manifestRules() {
        fun bad(json: String, id: Int) {
            try { parseManifest(json, 64); fail(json) } catch (e: ToolProblem) { assertEquals(json, id, e.text.id) }
        }
        bad("not json", R.string.ctool_bad_manifest)
        bad(manifestJson(perms = "\"camera\": true"), R.string.ctool_unknown_permission)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"127.0.0.1\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"localhost\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"printer.local\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"*.github.com\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"gіthub.com\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"download\": {\"maxMb\": 5}"), R.string.ctool_missing_field)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"a.com\"]}, \"download\": {\"maxMb\": 5000}"), R.string.ctool_missing_field)
        bad(manifestJson(id = "../evil"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"minVersion\": 999"), R.string.ctool_too_new)
        bad(manifestJson().replace("\"api\": 2", "\"api\": 1"), R.string.ctool_missing_field)
        bad(manifestJson().replace("\"logo\": \"logo.svg\"", "\"logo\": \"icon.png\""), R.string.ctool_missing_field)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"a.com:8443\"]}"), R.string.ctool_bad_host)
        bad(manifestJson(perms = "\"network\": {\"hosts\": [\"a.com\"], \"local\": true}"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"buttons\": [{\"id\": \"go\", \"label\": \"Go\", \"place\": \"anywhere\"}]"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"buttons\": [{\"id\": \"go\", \"label\": \"Go\", \"kinds\": [\"window\"]}]"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"buttons\": [{\"id\": \"go\", \"label\": \"A label that is far too long\"}]"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"settings\": [{\"id\": \"c\", \"type\": \"colour\", \"default\": \"red\"}]"), R.string.ctool_missing_field)
        bad(manifestJson(extra = ", \"settings\": [{\"id\": \"v\", \"type\": \"video\"}]"), R.string.ctool_missing_field)
        val ok = parseManifest(manifestJson(perms = "\"network\": {\"hosts\": [\"API.github.com\"]}, \"download\": {\"maxMb\": 5}, \"theme\": true, \"haptics\": true",
            extra = ", \"badge\": true, \"ticks\": true, \"buttons\": [{\"id\": \"go\", \"label\": \"Go\", \"kinds\": [\"text\"]}], \"settings\": [{\"id\": \"c\", \"type\": \"colour\", \"default\": \"#aabbcc\"}]"), 64)
        assertEquals(listOf("api.github.com"), ok.hosts)
        assertEquals(setOf(Perm.Network, Perm.Download, Perm.Theme, Perm.Haptics), ok.perms)
        assertEquals(listOf(ToolButton("go", "Go", "layer", setOf("text"))), ok.buttons)
        assertEquals("#AABBCC", ok.settings.single().default)
        assertEquals(true, ok.badge && ok.ticks)
    }
}

class ToolLogoTest {
    @Test fun logosAreLineIconsOnly() {
        for (name in ExampleTools) org.junit.Assert.assertNotNull(name, ToolLogo.parse(exampleTool(name).getValue("logo.svg").decodeToString()))
        val good = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor"><g stroke-width="2"><path d="M3 3L21 21"/></g></svg>"""
        org.junit.Assert.assertNotNull(ToolLogo.parse(good))
        for (bad in listOf(
            good.replace("0 0 24 24", "0 0 48 48"),
            good.replace("currentColor", "#ff0000"),
            good.replace("<g ", "<script>alert(1)</script><g "),
            good.replace("<path ", "<image href=\"https://x.com/a.png\"/><path "),
            good.replace("<path ", "<path style=\"fill:red\" "),
            good.replace("M3 3L21 21", "url(#x)"),
            "<!DOCTYPE svg [<!ENTITY a \"b\">]>$good",
            """<svg viewBox="0 0 24 24"><text>Hi</text></svg>""",
            """<svg viewBox="0 0 24 24"></svg>""",
            "not xml",
        )) org.junit.Assert.assertNull(bad, ToolLogo.parse(bad))
    }
}
