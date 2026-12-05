package app.absentmotion.tools.custom

import app.absentmotion.R
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

internal const val TOOL_API = 2
internal const val MAX_PACKAGE_BYTES = 2 shl 20
internal const val MAX_UNPACKED_BYTES = 4 shl 20
internal const val MAX_SOURCE_BYTES = 256 shl 10
internal const val MAX_WASM_BYTES = 1 shl 20
internal const val MAX_WASM_FILES = 4
internal const val MAX_LOGO_BYTES = 16 shl 10
internal const val MAX_FILES = 16
internal const val SIGNATURE_FILE = "signature.json"
internal const val LISTING_PREFIX = "AbsentMotion tool v2\n"
private val FixedFiles = setOf("tool.json", "main.js", "logo.svg", "README.md", "LICENSE", "LICENSE.txt", SIGNATURE_FILE)
internal val WasmName = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,58}\\.wasm")

internal fun allowedFile(name: String) = name in FixedFiles || WasmName.matches(name)

class ToolProblem(val text: UiText) : Exception(text.id.toString() + " " + text.args.joinToString(" "))

internal fun problem(id: Int, vararg args: Any): Nothing = throw ToolProblem(txt(id, *args))

enum class Perm(val id: String, val sensitive: Boolean) {
    Media("media", false), Storage("storage", false), Project("project", true), Theme("theme", false), Haptics("haptics", false),
    Network("network", true), Download("download", true), Clipboard("clipboard", false), Save("save", false)
}

data class ToolInput(
    val id: String, val type: String, val label: String, val options: List<String> = emptyList(),
    val default: Any? = null, val min: Double = 0.0, val max: Double = 100.0, val step: Double = 1.0,
)

data class ToolButton(val id: String, val label: String, val place: String, val kinds: Set<String>)

data class ToolManifest(
    val id: String, val name: String, val version: Long, val versionName: String, val api: Int, val minVersion: Int, val creator: String,
    val description: String, val where: Set<String>, val inputs: List<ToolInput>, val settings: List<ToolInput>, val buttons: List<ToolButton>,
    val badge: Boolean, val ticks: Boolean, val perms: Set<Perm>, val hosts: List<String>, val downloadMb: Int,
)

internal val FileTypes = setOf("video", "image", "audio", "media", "videos")
internal val InputTypes = FileTypes + setOf("number", "choice", "switch", "text", "colour")
internal val SettingTypes = setOf("number", "choice", "switch", "text", "colour")
internal val LayerKinds = setOf("text", "shape", "image", "video", "audio", "drawing", "camera", "model", "group", "light", "null")
private val IdPattern = Regex("[a-z0-9][a-z0-9._-]{0,63}")
private val FieldPattern = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
private val Colour = Regex("#[0-9A-Fa-f]{6}")
internal const val MAX_DOWNLOAD_MB = 200
private const val MAX_BUTTONS = 8

private val Breaks = setOf(Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR).map { it.toInt() }

private fun plain(s: String, key: String): String = s.also { if (it.any { c -> c.isISOControl() || Character.getType(c) in Breaks }) problem(R.string.ctool_missing_field, key) }

private fun fields(json: JSONObject, key: String, types: Set<String>): List<ToolInput> {
    val list = json.optJSONArray(key) ?: JSONArray()
    if (list.length() > 24) problem(R.string.ctool_missing_field, key)
    val seen = HashSet<String>()
    return List(list.length()) { i ->
        val o = list.optJSONObject(i) ?: problem(R.string.ctool_missing_field, key)
        val id = o.optString("id")
        val type = o.optString("type")
        if (!FieldPattern.matches(id) || !seen.add(id) || type !in types) problem(R.string.ctool_missing_field, "$key.$id")
        val label = plain(o.optString("label", id).trim().take(60), "$key.$id")
        val options = o.optJSONArray("options")?.let { a -> List(a.length()) { plain(a.optString(it).take(60), "$key.$id") } }.orEmpty()
        if (type == "choice" && options.size !in 1..12) problem(R.string.ctool_missing_field, "$key.$id.options")
        val min = o.optDouble("min", 0.0)
        val max = o.optDouble("max", 100.0)
        val step = o.optDouble("step", 1.0)
        if (type == "number" && (!min.isFinite() || !max.isFinite() || min >= max || !(step > 0))) problem(R.string.ctool_missing_field, "$key.$id")
        val default = when (type) {
            "number" -> o.optDouble("default", min).let { if (it.isFinite()) it else min }.coerceIn(min, max)
            "choice" -> o.optInt("default", 0).coerceIn(0, options.size - 1)
            "switch" -> o.optBoolean("default", false)
            "text" -> plain(o.optString("default", "").take(500), "$key.$id")
            "colour" -> o.optString("default", "#FFFFFF").takeIf { Colour.matches(it) }?.uppercase() ?: problem(R.string.ctool_missing_field, "$key.$id")
            else -> null
        }
        ToolInput(id, type, label, options, default, min, max, step)
    }
}

internal fun parseManifest(text: String, appVersion: Int): ToolManifest {
    val json = runCatching { JSONObject(text) }.getOrNull() ?: problem(R.string.ctool_bad_manifest)
    fun str(key: String, max: Int, required: Boolean = true): String {
        val value = json.opt(key)
        if (value == null || value == JSONObject.NULL) return if (required) problem(R.string.ctool_missing_field, key) else ""
        val s = (value as? String)?.trim() ?: problem(R.string.ctool_missing_field, key)
        if (s.length > max || (required && s.isEmpty())) problem(R.string.ctool_missing_field, key)
        return plain(s, key)
    }
    val api = json.optInt("api", 0)
    val minVersion = json.optInt("minVersion", 0)
    if (api > TOOL_API || minVersion > appVersion) problem(R.string.ctool_too_new)
    if (api != TOOL_API) problem(R.string.ctool_missing_field, "api")
    val id = str("id", 64)
    if (!IdPattern.matches(id)) problem(R.string.ctool_missing_field, "id")
    val version = json.optLong("version", -1)
    if (version !in 1..999_999_999) problem(R.string.ctool_missing_field, "version")
    if (json.optString("logo", "") != "logo.svg") problem(R.string.ctool_missing_field, "logo")
    val inputs = fields(json, "inputs", InputTypes)
    val where = json.optJSONArray("where")?.let { a -> List(a.length()) { a.optString(it) }.toSet() } ?: if (inputs.isNotEmpty()) setOf("home") else emptySet()
    if (!where.all { it == "home" || it == "editor" }) problem(R.string.ctool_missing_field, "where")
    val perms = LinkedHashSet<Perm>()
    var hosts = emptyList<String>()
    var downloadMb = 0
    val asked = json.optJSONObject("permissions") ?: JSONObject()
    for (key in asked.keys()) {
        val perm = Perm.entries.firstOrNull { it.id == key } ?: problem(R.string.ctool_unknown_permission, key)
        val value = asked.get(key)
        if (value == false) continue
        perms += perm
        when (perm) {
            Perm.Network -> {
                val o = value as? JSONObject ?: problem(R.string.ctool_missing_field, "permissions.network")
                if (o.length() != 1 || !o.has("hosts")) problem(R.string.ctool_missing_field, "permissions.network")
                val list = o.optJSONArray("hosts") ?: JSONArray()
                hosts = List(list.length()) { list.optString(it).trim().lowercase() }.distinct()
                if (hosts.isEmpty() || hosts.size > 16) problem(R.string.ctool_missing_field, "permissions.network.hosts")
                hosts.forEach { h -> if (':' in h || allowedHost(h, false) == null) problem(R.string.ctool_bad_host, h) }
            }
            Perm.Download -> {
                downloadMb = if (value == true) 20 else (value as? JSONObject)?.optInt("maxMb", 20) ?: problem(R.string.ctool_missing_field, "permissions.download")
                if (downloadMb !in 1..MAX_DOWNLOAD_MB) problem(R.string.ctool_missing_field, "permissions.download.maxMb")
            }
            else -> if (value != true) problem(R.string.ctool_missing_field, "permissions.$key")
        }
    }
    if (Perm.Download in perms && Perm.Network !in perms) problem(R.string.ctool_missing_field, "permissions.network")
    val buttonList = json.optJSONArray("buttons") ?: JSONArray()
    if (buttonList.length() > MAX_BUTTONS) problem(R.string.ctool_missing_field, "buttons")
    val buttonIds = HashSet<String>()
    val buttons = List(buttonList.length()) { i ->
        val o = buttonList.optJSONObject(i) ?: problem(R.string.ctool_missing_field, "buttons")
        val buttonId = o.optString("id")
        if (!FieldPattern.matches(buttonId) || !buttonIds.add(buttonId)) problem(R.string.ctool_missing_field, "buttons.$buttonId")
        val label = plain(o.optString("label", "").trim(), "buttons.$buttonId")
        if (label.isEmpty() || label.length > 24) problem(R.string.ctool_missing_field, "buttons.$buttonId.label")
        val place = o.optString("place", "layer")
        if (place != "layer") problem(R.string.ctool_missing_field, "buttons.$buttonId.place")
        val kinds = o.optJSONArray("kinds")?.let { a -> List(a.length()) { a.optString(it) }.toSet() }.orEmpty()
        if (!LayerKinds.containsAll(kinds)) problem(R.string.ctool_missing_field, "buttons.$buttonId.kinds")
        ToolButton(buttonId, label, place, kinds)
    }
    val badge = json.optBoolean("badge", false)
    val ticks = json.optBoolean("ticks", false)
    if (where.isEmpty() && buttons.isEmpty() && !ticks) problem(R.string.ctool_missing_field, "where")
    if (json.optString("main", "main.js") != "main.js") problem(R.string.ctool_missing_field, "main")
    return ToolManifest(
        id, str("name", 40), version, str("versionName", 16, required = false).ifEmpty { version.toString() }, api, minVersion, str("creator", 40),
        str("description", 300, required = false), where, inputs, fields(json, "settings", SettingTypes), buttons, badge, ticks, perms, hosts, downloadMb,
    )
}

internal class ZipEntryInfo(val name: String, val method: Int, val flags: Int, val crc: Long, val packed: Long, val size: Long, val mode: Int, val offset: Long)

private fun ByteArray.u16(at: Int) = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
private fun ByteArray.u32(at: Int) = u16(at).toLong() or (u16(at + 2).toLong() shl 16)

internal fun zipEntries(zip: ByteArray): List<ZipEntryInfo> {
    val bad = { problem(R.string.ctool_bad_zip) }
    if (zip.size < 22 || zip.size > MAX_PACKAGE_BYTES) bad()
    var end = -1
    for (i in zip.size - 22 downTo maxOf(0, zip.size - 22 - 0xFFFF)) {
        if (zip.u32(i) == 0x06054b50L && i + 22 + zip.u16(i + 20) == zip.size) { end = i; break }
    }
    if (end < 0) bad()
    val count = zip.u16(end + 10)
    if (zip.u16(end + 4) != 0 || zip.u16(end + 6) != 0 || zip.u16(end + 8) != count || count == 0 || count > MAX_FILES) bad()
    val cenSize = zip.u32(end + 12)
    var at = zip.u32(end + 16)
    if (at + cenSize != end.toLong()) bad()
    return List(count) {
        if (at + 46 > end || zip.u32(at.toInt()) != 0x02014b50L) bad()
        val p = at.toInt()
        val nameLength = zip.u16(p + 28)
        val extra = zip.u16(p + 30)
        val comment = zip.u16(p + 32)
        if (p + 46 + nameLength + extra + comment > end) bad()
        val raw = zip.copyOfRange(p + 46, p + 46 + nameLength)
        val name = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString() }.getOrNull() ?: bad()
        val entry = ZipEntryInfo(name, zip.u16(p + 10), zip.u16(p + 8), zip.u32(p + 16), zip.u32(p + 20), zip.u32(p + 24), (zip.u32(p + 38) ushr 16).toInt(), zip.u32(p + 42))
        at += 46L + nameLength + extra + comment
        entry
    }
}

internal fun unzipTool(zip: ByteArray): Map<String, ByteArray> {
    val entries = zipEntries(zip)
    val files = LinkedHashMap<String, ByteArray>()
    var total = 0L
    val lower = HashSet<String>()
    for (e in entries) {
        val type = e.mode and 0xF000
        when {
            e.name.isEmpty() || e.name.length > 64 || e.name.contains('/') || e.name.contains('\\') || e.name.contains(':') || e.name.startsWith(".") || e.name.contains("..") ->
                problem(R.string.ctool_bad_name, e.name)
            type == 0xA000 -> problem(R.string.ctool_link, e.name)
            type != 0 && type != 0x8000 -> problem(R.string.ctool_bad_name, e.name)
            !allowedFile(e.name) -> problem(R.string.ctool_extra_file, e.name)
            !lower.add(e.name.lowercase()) -> problem(R.string.ctool_duplicate, e.name)
            e.flags and 1 != 0 || e.method !in setOf(0, 8) || e.size > MAX_UNPACKED_BYTES || e.packed > MAX_PACKAGE_BYTES -> problem(R.string.ctool_bad_zip)
        }
        val local = e.offset.toInt()
        if (e.offset + 30 > zip.size || zip.u32(local) != 0x04034b50L) problem(R.string.ctool_bad_zip)
        val nameLength = zip.u16(local + 26)
        val start = local + 30 + nameLength + zip.u16(local + 28)
        val described = zip.u16(local + 6) and 8 != 0
        if (zip.u16(local + 6) != e.flags || zip.u16(local + 8) != e.method ||
            !described && (zip.u32(local + 14) != e.crc || zip.u32(local + 18) != e.packed || zip.u32(local + 22) != e.size)) problem(R.string.ctool_bad_zip)
        if (local + 30 + nameLength > zip.size || !zip.copyOfRange(local + 30, local + 30 + nameLength).contentEquals(e.name.toByteArray(Charsets.UTF_8))) problem(R.string.ctool_bad_zip)
        if (start + e.packed > zip.size) problem(R.string.ctool_bad_zip)
        total += e.size
        if (total > MAX_UNPACKED_BYTES) problem(R.string.ctool_too_big)
        val bytes = if (e.method == 0) zip.copyOfRange(start, start + e.packed.toInt()) else inflate(zip, start, e.packed.toInt(), e.size.toInt())
        if (bytes.size.toLong() != e.size || CRC32().apply { update(bytes) }.value != e.crc) problem(R.string.ctool_bad_zip)
        files[e.name] = bytes
    }
    checkFiles(files)
    return files
}

internal fun checkFiles(files: Map<String, ByteArray>) {
    if ("tool.json" !in files || "main.js" !in files || "logo.svg" !in files) problem(R.string.ctool_missing_file)
    if (files.keys.any { !allowedFile(it) }) problem(R.string.ctool_extra_file, files.keys.first { !allowedFile(it) })
    if (files.getValue("main.js").size > MAX_SOURCE_BYTES || files.getValue("logo.svg").size > MAX_LOGO_BYTES) problem(R.string.ctool_too_big)
    val wasm = files.filterKeys { WasmName.matches(it) }
    if (wasm.size > MAX_WASM_FILES || wasm.values.any { it.size > MAX_WASM_BYTES } || files.values.sumOf { it.size.toLong() } > MAX_UNPACKED_BYTES) problem(R.string.ctool_too_big)
}

private fun inflate(zip: ByteArray, start: Int, packed: Int, size: Int): ByteArray {
    val inflater = Inflater(true)
    try {
        inflater.setInput(zip, start, packed)
        val out = ByteArray(size)
        var n = 0
        while (n < size) {
            val got = inflater.inflate(out, n, size - n)
            if (got == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break
            n += got
        }
        if (n != size || !inflater.finished() && inflater.inflate(ByteArray(1)) > 0) problem(R.string.ctool_bad_zip)
        return out
    } finally {
        inflater.end()
    }
}

internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun canonicalListing(files: Map<String, ByteArray>): String = buildString {
    append(LISTING_PREFIX)
    files.keys.filter { it != SIGNATURE_FILE }.sortedWith { a, b -> compareBytes(a.toByteArray(), b.toByteArray()) }.forEach { name ->
        val bytes = files.getValue(name)
        append(name).append('\t').append(bytes.size).append('\t').append(sha256Hex(bytes)).append('\n')
    }
}

private fun compareBytes(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
        if (d != 0) return d
    }
    return a.size - b.size
}

internal fun packageHash(files: Map<String, ByteArray>): String = sha256Hex(canonicalListing(files).toByteArray(Charsets.UTF_8))
