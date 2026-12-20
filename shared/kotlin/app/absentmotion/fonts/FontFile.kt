package app.absentmotion.fonts

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

enum class FontProblem { NotFont, Unsupported, TooLarge, AlreadyImported, Corrupted, Unreadable, NoFonts, ZipTooBig }

class FontImportError(val problem: FontProblem) : Exception(problem.name)

enum class FontKind(val extension: String) { Ttf("ttf"), Otf("otf"), Ttc("ttc"), Woff(""), Woff2("") }

const val MAX_FONT_BYTES = 32 * 1024 * 1024
const val MAX_ZIP_BYTES = 50 * 1024 * 1024
const val MAX_ZIP_FONTS = 50

internal val ImportableSfntExtensions = setOf("ttf", "otf", "ttc", "otc")
private val ZipFontExtensions = ImportableSfntExtensions + setOf("woff", "woff2")

fun isZip(bytes: ByteArray) = bytes.size > 3 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

fun zipFonts(raw: ByteArray): List<Pair<String, ByteArray>> {
    val found = ArrayList<Pair<String, ByteArray>>()
    streamZipFonts({ raw.inputStream() }) { name, bytes -> found += name to bytes }
    return found
}

fun streamZipFonts(open: () -> java.io.InputStream, onEntry: (String, ByteArray) -> Unit) {
    var processed = 0
    try {
        streamZipFonts(open, Charsets.UTF_8, 0) { name, bytes ->
            onEntry(name, bytes)
            processed++
        }
    } catch (e: Exception) {
        if (e is FontImportError && e.problem != FontProblem.Corrupted) throw e
        streamZipFonts(open, Charsets.ISO_8859_1, processed, onEntry)
    }
}

private fun streamZipFonts(open: () -> java.io.InputStream, names: java.nio.charset.Charset, skip: Int, onEntry: (String, ByteArray) -> Unit): Int {
    var total = 0L
    var count = 0
    var seen = 0
    try {
        java.util.zip.ZipInputStream(open(), names).use { zip ->
            val chunk = ByteArray(8192)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val parts = entry.name.replace('\\', '/').split('/')
                val wanted = "__MACOSX" !in parts && parts.none { it.startsWith(".") } && parts.last().substringAfterLast('.', "").lowercase() in ZipFontExtensions
                val deliver = wanted && seen >= skip
                val sink = if (deliver) ByteArrayOutputStream() else null
                var size = 0L
                while (true) {
                    val read = zip.read(chunk)
                    if (read < 0) break
                    size += read
                    total += read
                    if (size > MAX_FONT_BYTES || total > MAX_ZIP_BYTES) throw FontImportError(FontProblem.ZipTooBig)
                    sink?.write(chunk, 0, read)
                }
                if (wanted) {
                    if (++count > MAX_ZIP_FONTS) throw FontImportError(FontProblem.ZipTooBig)
                    seen++
                    if (deliver) onEntry(parts.last(), sink!!.toByteArray())
                }
            }
        }
    } catch (e: Exception) { throw if (e is FontImportError || e is IllegalArgumentException && names == Charsets.UTF_8) e else FontImportError(FontProblem.Corrupted) }
    return seen
}

fun daFontUrl(query: String?): String {
    val text = query?.trim().orEmpty()
    return if (text.isEmpty()) "https://www.dafont.com/" else "https://www.dafont.com/search.php?q=" + java.net.URLEncoder.encode(text, "UTF-8")
}

private val RequiredTables = listOf("cmap", "head", "maxp")
private val OutlineTables = listOf("glyf", "CFF ", "CFF2", "COLR", "CBDT", "EBDT", "sbix")
private val NeededTables = RequiredTables + OutlineTables + listOf("loca", "hhea")

fun fontKind(bytes: ByteArray): FontKind? = when (tag(bytes, 0)) {
    "\u0000\u0001\u0000\u0000", "true" -> FontKind.Ttf
    "OTTO" -> FontKind.Otf
    "ttcf" -> FontKind.Ttc
    "wOFF" -> FontKind.Woff
    "wOF2" -> FontKind.Woff2
    else -> null
}

fun checkedFont(bytes: ByteArray): Pair<ByteArray, FontKind> {
    if (bytes.size > MAX_FONT_BYTES) throw FontImportError(FontProblem.TooLarge)
    val kind = fontKind(bytes) ?: throw FontImportError(if (tag(bytes, 0) == "typ1" || bytes.startsWith("%!PS-AdobeFont")) FontProblem.Unsupported else FontProblem.NotFont)
    val (font, faces) = when (kind) {
        FontKind.Woff, FontKind.Woff2 -> {
            val sfnt = try { if (kind == FontKind.Woff) woffToSfnt(bytes) else woff2ToSfnt(bytes) } catch (e: FontImportError) { throw e } catch (_: Exception) { throw FontImportError(FontProblem.Corrupted) }
            return checkedFont(sfnt)
        }
        FontKind.Ttc -> {
            val count = u32(bytes, 8)
            if (bytes.size < 12 || count < 1 || count > 1000 || 12 + count * 4 > bytes.size) throw FontImportError(FontProblem.Corrupted)
            for (i in 0 until count.toInt()) requireSfnt(bytes, u32(bytes, 12 + i * 4).toInt())
            bytes to count.toInt()
        }
        else -> { requireSfnt(bytes, 0); withUnicodeCmap(bytes) to 1 }
    }
    if (!app.absentmotion.platform.engineOpensFont(font, faces)) throw FontImportError(FontProblem.Corrupted)
    return font to kind
}

private fun requireSfnt(bytes: ByteArray, at: Int) {
    if (at < 0 || at.toLong() + 12 > bytes.size) throw FontImportError(FontProblem.Corrupted)
    val count = u16(bytes, at + 4)
    if (count < 1 || at.toLong() + 12 + count * 16 > bytes.size) throw FontImportError(FontProblem.Corrupted)
    val tags = HashSet<String>()
    for (i in 0 until count) {
        val record = at + 12 + i * 16
        val tag = tag(bytes, record)
        val offset = u32(bytes, record + 8)
        val length = u32(bytes, record + 12)
        if (length == 0L) continue
        if (offset + length > bytes.size) {
            if (tag in NeededTables) throw FontImportError(FontProblem.Corrupted)
            continue
        }
        tags += tag
    }
    if (!tags.containsAll(RequiredTables)) throw FontImportError(FontProblem.Corrupted)
    if (OutlineTables.none { it in tags }) throw FontImportError(if ("SVG " in tags) FontProblem.Unsupported else FontProblem.Corrupted)
}

private class Table(val tag: String, val data: ByteArray)

private fun tables(bytes: ByteArray): List<Table> = (0 until u16(bytes, 4)).mapNotNull { i ->
    val record = 12 + i * 16
    val tag = tag(bytes, record)
    val offset = u32(bytes, record + 8)
    val length = u32(bytes, record + 12).let { if (tag == "hmtx" || tag == "vmtx") minOf(it, (bytes.size - offset) and 3L.inv()) else it }
    if (length <= 0 || offset + length > bytes.size) null else Table(tag, bytes.copyOfRange(offset.toInt(), (offset + length).toInt()))
}

private fun checksum(data: ByteArray): Long {
    var sum = 0L
    for (i in data.indices) sum += (data[i].toLong() and 255) shl (24 - 8 * (i % 4))
    return sum and 0xFFFFFFFFL
}

internal fun withTable(font: ByteArray, tag: String, data: ByteArray): ByteArray =
    sfnt(font.copyOfRange(0, 4), tables(font).filter { it.tag != tag } + Table(tag, data))

private fun sfnt(flavor: ByteArray, list: List<Table>): ByteArray {
    val tables = list.sortedBy { it.tag }
    val out = ByteArrayOutputStream()
    fun put16(v: Int) { out.write(v ushr 8 and 255); out.write(v and 255) }
    fun put32(v: Long) { put16((v ushr 16).toInt() and 0xFFFF); put16(v.toInt() and 0xFFFF) }
    var power = 1
    var log = 0
    while (power * 2 <= tables.size) { power *= 2; log++ }
    out.write(flavor, 0, 4)
    put16(tables.size); put16(power * 16); put16(log); put16(tables.size * 16 - power * 16)
    var offset = 12L + tables.size * 16
    val datas = tables.map { if (it.tag == "head" && it.data.size >= 12) it.data.copyOf().also { d -> d.fill(0, 8, 12) } else it.data }
    tables.forEachIndexed { i, table ->
        out.write(table.tag.toByteArray(Charsets.ISO_8859_1))
        put32(checksum(datas[i])); put32(offset); put32(datas[i].size.toLong())
        offset += (datas[i].size + 3) / 4 * 4
    }
    datas.forEach { out.write(it); repeat((4 - it.size % 4) % 4) { out.write(0) } }
    val result = out.toByteArray()
    val head = tables.indexOfFirst { it.tag == "head" }
    if (head >= 0 && datas[head].size >= 12) {
        val at = u32(result, 12 + head * 16 + 8).toInt() + 8
        val adjust = (0xB1B0AFBAL - checksum(result)) and 0xFFFFFFFFL
        for (k in 0 until 4) result[at + k] = (adjust ushr (24 - 8 * k)).toByte()
    }
    return result
}

private const val MacRoman = "\u00C4\u00C5\u00C7\u00C9\u00D1\u00D6\u00DC\u00E1\u00E0\u00E2\u00E4\u00E3\u00E5\u00E7\u00E9\u00E8\u00EA\u00EB\u00ED\u00EC\u00EE\u00EF\u00F1\u00F3\u00F2\u00F4\u00F6\u00F5\u00FA\u00F9\u00FB\u00FC\u2020\u00B0\u00A2\u00A3\u00A7\u2022\u00B6\u00DF\u00AE\u00A9\u2122\u00B4\u00A8\u2260\u00C6\u00D8\u221E\u00B1\u2264\u2265\u00A5\u00B5\u2202\u2211\u220F\u03C0\u222B\u00AA\u00BA\u03A9\u00E6\u00F8\u00BF\u00A1\u00AC\u221A\u0192\u2248\u2206\u00AB\u00BB\u2026\u00A0\u00C0\u00C3\u00D5\u0152\u0153\u2013\u2014\u201C\u201D\u2018\u2019\u00F7\u25CA\u00FF\u0178\u2044\u20AC\u2039\u203A\uFB01\uFB02\u2021\u00B7\u201A\u201E\u2030\u00C2\u00CA\u00C1\u00CB\u00C8\u00CD\u00CE\u00CF\u00CC\u00D3\u00D4\uF8FF\u00D2\u00DA\u00DB\u00D9\u0131\u02C6\u02DC\u00AF\u02D8\u02D9\u02DA\u00B8\u02DD\u02DB\u02C7"

private fun cmapCodes(cmap: ByteArray, at: Int): Map<Int, Int> {
    val found = HashMap<Int, Int>()
    when (u16(cmap, at)) {
        0 -> for (b in 0 until 256) if (at + 6 + b < cmap.size) found[b] = cmap[at + 6 + b].toInt() and 255
        6 -> { val first = u16(cmap, at + 6); for (i in 0 until u16(cmap, at + 8)) found[first + i] = u16(cmap, at + 10 + i * 2) }
        4 -> {
            val segments = u16(cmap, at + 6) / 2
            var budget = 0x20000
            for (s in 0 until segments) {
                val end = u16(cmap, at + 14 + s * 2)
                val start = u16(cmap, at + 16 + segments * 2 + s * 2)
                val delta = u16(cmap, at + 16 + segments * 4 + s * 2)
                val rangeAt = at + 16 + segments * 6 + s * 2
                val range = u16(cmap, rangeAt)
                for (code in start..minOf(end, 0xFFFE)) {
                    if (--budget < 0) break
                    val glyph = if (range == 0) code + delta else u16(cmap, rangeAt + range + (code - start) * 2).let { if (it == 0) 0 else it + delta }
                    found[code] = glyph and 0xFFFF
                }
            }
        }
    }
    return found.filterValues { it != 0 }
}

internal fun cmapFormat4(codes: Map<Int, Int>): ByteArray? {
    val sorted = codes.keys.filter { it < 0xFFFF }.sorted()
    val runs = ArrayList<IntRange>()
    for (code in sorted) if (runs.isNotEmpty() && runs.last().last == code - 1) runs[runs.size - 1] = runs.last().first..code else runs += code..code
    val segments = runs.size + 1
    val length = 16 + segments * 8 + sorted.size * 2
    if (sorted.isEmpty() || length > 0xFFFF) return null
    val out = ByteArrayOutputStream()
    fun put16(v: Int) { out.write(v ushr 8 and 255); out.write(v and 255) }
    var power = 1
    var log = 0
    while (power * 2 <= segments) { power *= 2; log++ }
    put16(4); put16(length); put16(0); put16(segments * 2); put16(power * 2); put16(log); put16(segments * 2 - power * 2)
    runs.forEach { put16(it.last) }; put16(0xFFFF); put16(0)
    runs.forEach { put16(it.first) }; put16(0xFFFF)
    runs.forEach { put16(0) }; put16(1)
    var before = 0
    runs.forEachIndexed { i, run -> put16((segments - i + before) * 2); before += run.count() }
    put16(0)
    sorted.forEach { put16(codes.getValue(it)) }
    return out.toByteArray()
}

private fun cmapGlyph(cmap: ByteArray, at: Int, code: Int): Int = when (u16(cmap, at)) {
    4 -> {
        val segments = u16(cmap, at + 6) / 2
        (0 until segments).firstOrNull { u16(cmap, at + 14 + it * 2) >= code }?.let { s ->
            val start = u16(cmap, at + 16 + segments * 2 + s * 2)
            val delta = u16(cmap, at + 16 + segments * 4 + s * 2)
            val rangeAt = at + 16 + segments * 6 + s * 2
            val range = u16(cmap, rangeAt)
            when {
                code < start -> 0
                range == 0 -> (code + delta) and 0xFFFF
                else -> u16(cmap, rangeAt + range + (code - start) * 2).let { if (it == 0) 0 else (it + delta) and 0xFFFF }
            }
        } ?: 0
    }
    12 -> (0 until minOf(u32(cmap, at + 12), 0x10000L).toInt()).map { at + 16 + it * 12 }
        .firstOrNull { u32(cmap, it) <= code && code <= u32(cmap, it + 4) }?.let { (u32(cmap, it + 8) + code - u32(cmap, it)).toInt() } ?: 0
    else -> cmapCodes(cmap, at)[code] ?: 0
}

private val upperOnly = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

fun uppercaseOnly(file: java.io.File, index: Int = 0): Boolean {
    if (upperOnly.size > 128) upperOnly.clear()
    return upperOnly.getOrPut("${file.path}:${file.lastModified()}:$index") {
        cmapOf(file, index)?.let { cmap -> ('A'..'Z').any { unicodeGlyph(cmap, it.code) != 0 } && ('a'..'z').none { unicodeGlyph(cmap, it.code) != 0 } } ?: false
    }
}

private fun cmapOf(file: java.io.File, index: Int, collections: Boolean = true): ByteArray? = runCatching {
    java.io.RandomAccessFile(file, "r").use { f ->
        fun read(at: Long, size: Int) = ByteArray(size).also { f.seek(at); f.readFully(it) }
        val collection = tag(read(0, 4), 0) == "ttcf"
        if (collection && !collections) return@use null
        val at = if (collection) u32(read(12L + index * 4, 4), 0) else 0L
        val count = u16(read(at, 12), 4)
        val records = read(at + 12, count * 16)
        val table = (0 until count).firstOrNull { tag(records, it * 16) == "cmap" } ?: return@use null
        val length = u32(records, table * 16 + 12)
        if (length > MAX_FONT_BYTES) null else read(u32(records, table * 16 + 8), length.toInt())
    }
}.getOrNull()

class FontAxis(val tag: String, val min: Float, val default: Float, val max: Float, val name: String?)

class FontFace(val family: String, val weight: Int, val italic: Boolean)

private fun tablesOf(file: java.io.File, index: Int, wanted: Set<String>): Map<String, ByteArray> = runCatching {
    java.io.RandomAccessFile(file, "r").use { f ->
        fun read(at: Long, size: Int) = ByteArray(size).also { f.seek(at); f.readFully(it) }
        val at = if (tag(read(0, 4), 0) == "ttcf") u32(read(12L + index * 4, 4), 0) else 0L
        val count = u16(read(at, 12), 4)
        val records = read(at + 12, count * 16)
        (0 until count).mapNotNull { i ->
            val name = tag(records, i * 16)
            val length = u32(records, i * 16 + 12)
            if (name !in wanted || length > MAX_FONT_BYTES) null else name to read(u32(records, i * 16 + 8), length.toInt())
        }.toMap()
    }
}.getOrDefault(emptyMap())

private fun nameText(name: ByteArray, id: Int): String? {
    fun rank(r: Int) = when { u16(name, r) == 3 && u16(name, r + 4) == 0x409 -> 0; u16(name, r) == 0 -> 1; u16(name, r) == 1 && u16(name, r + 4) == 0 -> 2; u16(name, r) == 3 -> 3; else -> 4 }
    val r = (0 until u16(name, 2)).map { 6 + it * 12 }.filter { u16(name, it + 6) == id && rank(it) < 4 }.minByOrNull(::rank) ?: return null
    val start = u16(name, 4) + u16(name, r + 10)
    val length = u16(name, r + 8)
    if (start + length > name.size) return null
    return String(name, start, length, if (u16(name, r) == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE).trim().ifBlank { null }
}

fun fontAxes(file: java.io.File, index: Int = 0): List<FontAxis> {
    val found = tablesOf(file, index, setOf("fvar", "name"))
    val fvar = found["fvar"] ?: return emptyList()
    val first = u16(fvar, 4)
    val size = u16(fvar, 10)
    fun fixed(at: Int) = u32(fvar, at).toInt() / 65536f
    return (0 until u16(fvar, 8)).mapNotNull { i ->
        val at = first.toLong() + i.toLong() * size
        if (size < 20 || at < 0 || at + 20 > fvar.size) null
        else if (u16(fvar, at.toInt() + 16) and 1 != 0) null
        else FontAxis(tag(fvar, at.toInt()), fixed(at.toInt() + 4), fixed(at.toInt() + 8), fixed(at.toInt() + 12), found["name"]?.let { nameText(it, u16(fvar, at.toInt() + 18)) })
    }.filter { it.min <= it.default && it.default <= it.max && it.min < it.max }
}

fun fontFace(file: java.io.File, index: Int = 0): FontFace? {
    val found = tablesOf(file, index, setOf("name", "OS/2", "head"))
    val name = found["name"] ?: return null
    val family = nameText(name, 16) ?: nameText(name, 1) ?: return null
    val os2 = found["OS/2"]?.takeIf { it.size >= 64 }
    return FontFace(family, os2?.let { u16(it, 4) }?.takeIf { it in 1..1000 } ?: 400,
        os2?.let { u16(it, 62) and 1 != 0 } ?: found["head"]?.let { u16(it, 44) and 2 != 0 } ?: false)
}

private fun unicodeMapped(cmap: ByteArray) = (0 until u16(cmap, 2)).any { u16(cmap, 4 + it * 8) == 0 || u16(cmap, 4 + it * 8) == 3 && u16(cmap, 6 + it * 8) in setOf(1, 10) }

private fun unicodeCopyResult(file: java.io.File, target: java.io.File): java.io.File? {
    if (target.isFile) return target
    if (file.length() > MAX_FONT_BYTES) return null
    val cmap = cmapOf(file, 0, collections = false) ?: return null
    if (unicodeMapped(cmap)) return null
    val bytes = file.readBytes()
    val fixed = withUnicodeCmap(bytes).takeIf { it !== bytes } ?: return null
    target.parentFile?.mkdirs()
    val part = java.io.File.createTempFile(".font-", ".part", target.parentFile)
    try {
        part.writeBytes(fixed)
        java.nio.file.Files.move(part.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } finally { part.delete() }
    return target
}

fun unicodeCopy(file: java.io.File, target: java.io.File): java.io.File? = runCatching { unicodeCopyResult(file, target) }.getOrNull()

fun unicodeMapsOnce(dir: java.io.File, marker: java.io.File) {
    if (marker.exists()) return
    var failed = false
    dir.listFiles()?.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.extension.lowercase() in setOf("ttf", "otf") }?.forEach { file ->
        val fixed = java.io.File(dir, ".font-${file.name}.part").also { it.delete() }
        val made = try {
            unicodeCopyResult(file, fixed)
        } catch (_: java.io.IOException) {
            failed = true
            fixed.delete()
            return@forEach
        } catch (_: Throwable) {
            fixed.delete()
            return@forEach
        } ?: return@forEach
        try {
            java.nio.file.Files.move(made.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.io.IOException) {
            failed = true
        } finally {
            fixed.delete()
        }
    }
    if (!failed) runCatching { marker.parentFile?.mkdirs(); marker.createNewFile() }
}

internal fun unicodeGlyph(cmap: ByteArray, code: Int): Int = (0 until u16(cmap, 2))
    .filter { u16(cmap, 4 + it * 8) == 0 || u16(cmap, 4 + it * 8) == 3 && u16(cmap, 6 + it * 8) in setOf(1, 10) }
    .firstNotNullOfOrNull {
        val offset = u32(cmap, 8 + it * 8)
        if (offset >= cmap.size) null else cmapGlyph(cmap, offset.toInt(), code).takeIf { glyph -> glyph != 0 }
    } ?: 0

internal fun fontTable(font: ByteArray, tag: String): ByteArray? = tables(font).firstOrNull { it.tag == tag }?.data

internal fun withUnicodeCmap(font: ByteArray): ByteArray {
    val cmap = tables(font).firstOrNull { it.tag == "cmap" }?.data ?: return font
    val count = u16(cmap, 2)
    val records = (0 until count).map { Triple(u16(cmap, 4 + it * 8), u16(cmap, 6 + it * 8), u32(cmap, 8 + it * 8).toInt()) }
    if (unicodeMapped(cmap)) return font
    val codes = java.util.TreeMap<Int, Int>()
    records.firstOrNull { it.first == 3 && it.second == 0 }?.let { symbol ->
        val mapped = cmapCodes(cmap, symbol.third)
        codes.putAll(mapped)
        mapped.forEach { (code, glyph) -> if (code in 0xF020..0xF0FF) codes.putIfAbsent(code - 0xF000, glyph) }
    }
    records.firstOrNull { it.first == 1 && it.second == 0 }?.let { roman ->
        cmapCodes(cmap, roman.third).forEach { (code, glyph) -> if (code in 0x20..0xFF) codes.putIfAbsent(if (code < 0x80) code else MacRoman[code - 0x80].code, glyph) }
    }
    val table = cmapFormat4(codes) ?: return font
    val out = ByteArrayOutputStream()
    fun put16(v: Int) { out.write(v ushr 8 and 255); out.write(v and 255) }
    fun put32(v: Int) { put16(v ushr 16 and 0xFFFF); put16(v and 0xFFFF) }
    val body = cmap.copyOfRange(minOf(4 + count * 8, cmap.size), cmap.size).let { it + ByteArray((4 - (cmap.size % 4)) % 4) }
    val added = 4 + (count + 1) * 8 + body.size
    put16(0); put16(count + 1)
    (records.map { Triple(it.first, it.second, it.third + 8) } + Triple(3, 1, added)).sortedWith(compareBy({ it.first }, { it.second })).forEach { put16(it.first); put16(it.second); put32(it.third) }
    out.write(body)
    out.write(table)
    return withTable(font, "cmap", out.toByteArray())
}

fun woffToSfnt(bytes: ByteArray): ByteArray {
    if (bytes.size < 44 || tag(bytes, 0) != "wOFF" || u32(bytes, 8) != bytes.size.toLong()) throw FontImportError(FontProblem.Corrupted)
    val count = u16(bytes, 12)
    if (count < 1 || 44 + count * 20 > bytes.size || u32(bytes, 16) > MAX_FONT_BYTES) throw FontImportError(FontProblem.Corrupted)
    class Table(val tag: ByteArray, val checksum: Long, val data: ByteArray)
    var unpacked = 0L
    val tables = (0 until count).map { i ->
        val entry = 44 + i * 20
        val offset = u32(bytes, entry + 4).toInt()
        val compressed = u32(bytes, entry + 8).toInt()
        val original = u32(bytes, entry + 12).toInt()
        if (offset < 0 || compressed < 0 || original < 0 || offset.toLong() + compressed > bytes.size || compressed > original || original > MAX_FONT_BYTES) throw FontImportError(FontProblem.Corrupted)
        unpacked += original
        if (unpacked > MAX_FONT_BYTES) throw FontImportError(FontProblem.TooLarge)
        val data = if (compressed == original) bytes.copyOfRange(offset, offset + compressed) else inflate(bytes, offset, compressed, original)
        Table(bytes.copyOfRange(entry, entry + 4), u32(bytes, entry + 16), data)
    }.sortedBy { String(it.tag, Charsets.ISO_8859_1) }
    var power = 1
    var log = 0
    while (power * 2 <= count) { power *= 2; log++ }
    val out = ByteArrayOutputStream()
    fun put16(v: Int) { out.write(v ushr 8 and 255); out.write(v and 255) }
    fun put32(v: Long) { put16((v ushr 16).toInt() and 0xFFFF); put16(v.toInt() and 0xFFFF) }
    out.write(bytes, 4, 4)
    put16(count); put16(power * 16); put16(log); put16(count * 16 - power * 16)
    var offset = 12L + count * 16
    for (table in tables) {
        out.write(table.tag)
        put32(table.checksum); put32(offset); put32(table.data.size.toLong())
        offset += (table.data.size + 3) / 4 * 4
    }
    for (table in tables) {
        out.write(table.data)
        repeat((4 - table.data.size % 4) % 4) { out.write(0) }
    }
    return out.toByteArray()
}

private val Woff2Tags = ("cmap head hhea hmtx maxp name OS/2 post cvt_ fpgm glyf loca prep CFF_ VORG EBDT EBLC gasp hdmx kern LTSH PCLT VDMX vhea vmtx " +
    "BASE GDEF GPOS GSUB EBSC JSTF MATH CBDT CBLC COLR CPAL SVG_ sbix acnt avar bdat bloc bsln cvar fdsc feat fmtx fvar gvar hsty just lcar mort morx " +
    "opbd prop trak Zapf Silf Glat Gloc Feat Sill").split(' ').map { it.replace('_', ' ') }

private fun corrupt(): Nothing = throw FontImportError(FontProblem.Corrupted)

private class Bytes(val data: ByteArray, var at: Int = 0, val end: Int = data.size) {
    fun need(n: Int) { if (n < 0 || at.toLong() + n > end) corrupt() }
    fun u8(): Int { need(1); return data[at++].toInt() and 255 }
    fun u16(): Int { need(2); return (u8() shl 8) or u8() }
    fun s16(): Int = u16().toShort().toInt()
    fun u32(): Long { need(4); return (u16().toLong() shl 16) or u16().toLong() }
    fun skip(n: Int) { need(n); at += n }
    fun bytes(n: Int): ByteArray { need(n); return data.copyOfRange(at, at + n).also { at += n } }
    fun part(n: Int): Bytes { need(n); return Bytes(data, at, at + n).also { at += n } }
    fun rest(): ByteArray = data.copyOfRange(at, end)
    fun u255(): Int = when (val code = u8()) { 253 -> u16(); 255 -> u8() + 253; 254 -> u8() + 506; else -> code }
    fun base128(): Long {
        var value = 0L
        for (i in 0 until 5) {
            val b = u8()
            if (i == 0 && b == 0x80 || value and 0xFE000000L != 0L) corrupt()
            value = (value shl 7) or (b and 0x7F).toLong()
            if (b and 0x80 == 0) return value
        }
        corrupt()
    }
}

private class Glyphs(val glyf: ByteArray, val loca: ByteArray, val xMins: IntArray)

private fun ByteArrayOutputStream.u16(v: Int) { write(v ushr 8 and 255); write(v and 255) }

private fun glyphsOf(r: Bytes): Glyphs {
    r.u16()
    val options = r.u16()
    val count = r.u16()
    val format = r.u16()
    val sizes = IntArray(7) { r.u32().also { if (it > MAX_FONT_BYTES) corrupt() }.toInt() }
    val contours = r.part(sizes[0]); val points = r.part(sizes[1]); val flags = r.part(sizes[2]); val stream = r.part(sizes[3])
    val composites = r.part(sizes[4]); val boxes = r.part(sizes[5]); val code = r.part(sizes[6])
    val overlap = if (options and 1 != 0) r.bytes((count + 7) / 8) else null
    val boxed = boxes.bytes(4 * ((count + 31) / 32))
    fun bit(map: ByteArray, g: Int) = map[g shr 3].toInt() and (0x80 shr (g and 7)) != 0
    fun sign(flag: Int, value: Int) = if (flag and 1 != 0) value else -value
    val out = ByteArrayOutputStream()
    val offsets = IntArray(count + 1)
    val xMins = IntArray(count)
    val align = if (format == 0) 2 else 4
    for (g in 0 until count) {
        offsets[g] = out.size()
        val n = contours.s16()
        val box = bit(boxed, g)
        if (n == 0) { if (box) corrupt(); continue }
        if (n < -1) corrupt()
        if (n == -1) {
            if (!box) corrupt()
            val start = composites.at
            var more: Boolean
            var instructions = false
            do {
                val f = composites.u16()
                composites.skip(2 + (if (f and 1 != 0) 4 else 2) + when { f and 8 != 0 -> 2; f and 0x40 != 0 -> 4; f and 0x80 != 0 -> 8; else -> 0 })
                instructions = instructions || f and 0x100 != 0
                more = f and 0x20 != 0
            } while (more)
            val bounds = IntArray(4) { boxes.s16() }
            xMins[g] = bounds[0]
            out.u16(0xFFFF); bounds.forEach { out.u16(it) }
            out.write(composites.data, start, composites.at - start)
            if (instructions) { val length = stream.u255(); out.u16(length); out.write(code.bytes(length)) }
        } else {
            val ends = IntArray(n)
            var total = 0
            for (c in 0 until n) { total += points.u255(); ends[c] = total - 1 }
            if (total > 0xFFFF) corrupt()
            val xs = IntArray(total); val ys = IntArray(total); val on = BooleanArray(total)
            var x = 0; var y = 0
            for (i in 0 until total) {
                val flag = flags.u8()
                on[i] = flag and 0x80 == 0
                val f = flag and 0x7F
                val dx: Int; val dy: Int
                when {
                    f < 10 -> { dx = 0; dy = sign(f, ((f and 14) shl 7) + stream.u8()) }
                    f < 20 -> { dx = sign(f, (((f - 10) and 14) shl 7) + stream.u8()); dy = 0 }
                    f < 84 -> { val b = f - 20; val c = stream.u8(); dx = sign(f, 1 + (b and 0x30) + (c shr 4)); dy = sign(f shr 1, 1 + ((b and 0x0C) shl 2) + (c and 0x0F)) }
                    f < 120 -> { val b = f - 84; dx = sign(f, 1 + ((b / 12) shl 8) + stream.u8()); dy = sign(f shr 1, 1 + (((b % 12) shr 2) shl 8) + stream.u8()) }
                    f < 124 -> { val a = stream.u8(); val b = stream.u8(); val c = stream.u8(); dx = sign(f, (a shl 4) + (b shr 4)); dy = sign(f shr 1, ((b and 15) shl 8) + c) }
                    else -> { val a = stream.u8(); val b = stream.u8(); val c = stream.u8(); val d = stream.u8(); dx = sign(f, (a shl 8) + b); dy = sign(f shr 1, (c shl 8) + d) }
                }
                x += dx; y += dy
                if (x !in -32768..32767 || y !in -32768..32767) corrupt()
                xs[i] = x; ys[i] = y
            }
            val length = stream.u255()
            val instructions = code.bytes(length)
            val bounds = if (box) IntArray(4) { boxes.s16() } else intArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
            xMins[g] = bounds[0]
            out.u16(n); bounds.forEach { out.u16(it) }
            ends.forEach { out.u16(it) }
            out.u16(length); out.write(instructions)
            val marks = IntArray(total)
            val xb = ByteArrayOutputStream(); val yb = ByteArrayOutputStream()
            for (i in 0 until total) {
                var m = if (on[i]) 1 else 0
                if (i == 0 && overlap != null && bit(overlap, g)) m = m or 0x40
                val ddx = xs[i] - (if (i > 0) xs[i - 1] else 0)
                val ddy = ys[i] - (if (i > 0) ys[i - 1] else 0)
                when { ddx == 0 -> m = m or 0x10; ddx in -255..255 -> { m = m or 0x02 or (if (ddx > 0) 0x10 else 0); xb.write(kotlin.math.abs(ddx)) } else -> { if (ddx !in -32768..32767) corrupt(); xb.u16(ddx) } }
                when { ddy == 0 -> m = m or 0x20; ddy in -255..255 -> { m = m or 0x04 or (if (ddy > 0) 0x20 else 0); yb.write(kotlin.math.abs(ddy)) } else -> { if (ddy !in -32768..32767) corrupt(); yb.u16(ddy) } }
                marks[i] = m
            }
            var i = 0
            while (i < total) {
                var j = i + 1
                while (j < total && marks[j] == marks[i] && j - i <= 255) j++
                if (j - i > 1) { out.write(marks[i] or 0x08); out.write(j - i - 1) } else out.write(marks[i])
                i = j
            }
            xb.writeTo(out); yb.writeTo(out)
        }
        while (out.size() % align != 0) out.write(0)
    }
    offsets[count] = out.size()
    if (format == 0 && out.size() > 0x1FFFE) corrupt()
    val loca = ByteArrayOutputStream()
    offsets.forEach { if (format == 0) loca.u16(it / 2) else { loca.u16(it ushr 16); loca.u16(it and 0xFFFF) } }
    return Glyphs(out.toByteArray(), loca.toByteArray(), xMins)
}

private fun plainXMins(glyf: ByteArray, loca: ByteArray, long: Boolean, count: Int): IntArray = IntArray(count) { g ->
    val r = Bytes(loca)
    val (from, to) = if (long) { r.at = g * 4; r.u32().toInt() to r.u32().toInt() } else { r.at = g * 2; r.u16() * 2 to r.u16() * 2 }
    if (to - from < 10 || to > glyf.size) 0 else Bytes(glyf, from + 2).s16()
}

private fun metricsOf(r: Bytes, xMins: IntArray, metrics: Int): ByteArray {
    val flags = r.u8()
    if (flags and 0xFC != 0 || flags and 3 == 0) corrupt()
    val count = xMins.size
    val wide = minOf(metrics, count)
    val advances = IntArray(wide) { r.u16() }
    val lsb = IntArray(count)
    for (i in 0 until wide) lsb[i] = if (flags and 1 != 0) xMins[i] else r.s16()
    for (i in wide until count) lsb[i] = if (flags and 2 != 0) xMins[i] else r.s16()
    val out = ByteArrayOutputStream()
    for (i in 0 until count) { if (i < wide) out.u16(advances[i]); out.u16(lsb[i]) }
    return out.toByteArray()
}

fun woff2ToSfnt(bytes: ByteArray): ByteArray {
    val head = Bytes(bytes)
    if (head.u32() != 0x774F4632L) corrupt()
    val flavor = bytes.copyOfRange(4, 8)
    if (head.u32() == 0x74746366L) throw FontImportError(FontProblem.Unsupported)
    if (head.u32() != bytes.size.toLong()) corrupt()
    val count = head.u16()
    head.skip(6)
    val packed = head.u32()
    head.at = 48
    if (count < 1) corrupt()
    class Entry(val tag: String, val original: Int, val stored: Int, val transformed: Boolean)
    val entries = List(count) {
        val flags = head.u8()
        val tag = if (flags and 63 == 63) String(head.bytes(4), Charsets.ISO_8859_1) else Woff2Tags[flags and 63]
        val original = head.base128()
        val transformed = if (tag == "glyf" || tag == "loca") flags shr 6 != 3 else flags shr 6 != 0
        val stored = if (transformed) head.base128() else original
        if (original > MAX_FONT_BYTES || stored > MAX_FONT_BYTES) throw FontImportError(FontProblem.TooLarge)
        Entry(tag, original.toInt(), stored.toInt(), transformed)
    }
    if (entries.map { it.tag }.toSet().size != count) corrupt()
    val total = entries.sumOf { it.stored.toLong() }
    if (total > MAX_FONT_BYTES) throw FontImportError(FontProblem.TooLarge)
    if (head.at + packed > bytes.size) corrupt()
    val data = ByteArray(total.toInt())
    org.brotli.dec.BrotliInputStream(java.io.ByteArrayInputStream(bytes, head.at, packed.toInt())).use { input ->
        var done = 0
        while (done < data.size) { val n = input.read(data, done, data.size - done); if (n < 0) break; done += n }
        if (done != data.size) corrupt()
    }
    var offset = 0
    val raw = entries.associate { e -> e.tag to Bytes(data, offset, offset + e.stored).also { offset += e.stored } }
    val transformed = entries.filter { it.transformed }.map { it.tag }.toSet()
    if (("glyf" in transformed) != ("loca" in transformed) || !setOf("glyf", "loca", "hmtx").containsAll(transformed)) corrupt()
    val glyphs = if ("glyf" in transformed) glyphsOf(raw.getValue("glyf")) else null
    fun table(tag: String) = raw[tag]?.let { Bytes(it.data, it.at, it.end) } ?: corrupt()
    val tables = entries.map { e ->
        Table(e.tag, when {
            glyphs != null && e.tag == "glyf" -> glyphs.glyf
            glyphs != null && e.tag == "loca" -> glyphs.loca
            e.tag == "hmtx" && e.transformed -> {
                val glyphCount = table("maxp").also { it.skip(4) }.u16()
                val xMins = glyphs?.xMins ?: plainXMins(table("glyf").rest(), table("loca").rest(), table("head").also { it.skip(50) }.s16() == 1, glyphCount)
                if (xMins.size != glyphCount) corrupt()
                metricsOf(table("hmtx"), xMins, table("hhea").also { it.skip(34) }.u16())
            }
            else -> table(e.tag).rest()
        })
    }
    return sfnt(flavor, tables)
}

private fun inflate(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(bytes, offset, length)
        val out = ByteArray(size)
        var done = 0
        while (done < size && !inflater.finished()) {
            val n = inflater.inflate(out, done, size - done)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            done += n
        }
        if (done != size) throw FontImportError(FontProblem.Corrupted)
        return out
    } finally { inflater.end() }
}

private fun ByteArray.startsWith(text: String) = size >= text.length && text.indices.all { this[it] == text[it].code.toByte() }

private fun tag(bytes: ByteArray, at: Int): String = if (at < 0 || at > bytes.size - 4) "" else String(bytes, at, 4, Charsets.ISO_8859_1)

private fun u16(bytes: ByteArray, at: Int): Int = if (at < 0 || at > bytes.size - 2) 0 else (bytes[at].toInt() and 255 shl 8) or (bytes[at + 1].toInt() and 255)

private fun u32(bytes: ByteArray, at: Int): Long = if (at < 0 || at > bytes.size - 4) 0 else (u16(bytes, at).toLong() shl 16) or u16(bytes, at + 2).toLong()
