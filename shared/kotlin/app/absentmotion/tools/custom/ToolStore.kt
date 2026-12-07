package app.absentmotion.tools.custom

import android.content.Context
import android.net.Uri
import app.absentmotion.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Review(
    val manifest: ToolManifest, val files: Map<String, ByteArray>, val hash: String, val signed: Boolean, val previous: InstalledTool?,
    val added: Set<Perm>, val addedHosts: List<String>, val source: String,
)

data class InstalledTool(
    val key: String, val manifest: ToolManifest, val folder: File, val hash: String, val signed: Boolean, val approvedHash: String,
    val approvedPerms: Set<Perm>, val approvedHosts: List<String>, val enabled: Boolean, val revoked: Boolean, val source: String,
) {
    val changed: Boolean get() = hash != approvedHash || !approvedPerms.containsAll(manifest.perms) || !approvedHosts.containsAll(manifest.hosts)
    val usable: Boolean get() = enabled && !revoked && !changed && (signed || ToolVerification.off)
    val files: File get() = File(folder, "files")
    fun file(name: String): ByteArray? = if (allowedFile(name) && name != SIGNATURE_FILE) File(files, name).takeIf { it.isFile }?.readBytes() else null
    val script: String get() = File(files, "main.js").readText()
}

internal fun toolKey(manifest: ToolManifest) = manifest.id + "@" + sha256Hex(manifest.creator.lowercase().toByteArray()).take(8)

private val SignedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

internal fun reviewOf(
    files: Map<String, ByteArray>, appVersion: Int, installed: List<InstalledTool>, seen: Map<String, Long> = emptyMap(), source: String = "file",
    keys: List<TrustKey> = ToolKeys, verify: Boolean = !ToolVerification.off,
): Review {
    checkFiles(files)
    requireSigned(files, keys, verify)
    val manifest = parseManifest(files.getValue("tool.json").decodeToString(), appVersion)
    runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(files.getValue("main.js"))) }.getOrNull() ?: problem(R.string.ctool_unreadable)
    ToolLogo.parse(files.getValue("logo.svg").decodeToString()) ?: problem(R.string.ctool_bad_logo)
    val hash = packageHash(files)
    val key = toolKey(manifest)
    val previous = installed.firstOrNull { it.key == key }
    val highest = maxOf(previous?.manifest?.version ?: 0L, seen[key] ?: 0L)
    when {
        previous != null && manifest.version == previous.manifest.version && hash == previous.hash -> problem(R.string.ctool_already_added)
        manifest.version < highest -> problem(R.string.ctool_older, highest.toString())
        previous != null && manifest.version == previous.manifest.version -> problem(R.string.ctool_same_version)
    }
    val added = if (previous == null) emptySet() else manifest.perms - previous.approvedPerms
    val addedHosts = if (previous == null) emptyList() else manifest.hosts - previous.approvedHosts.toSet()
    return Review(manifest, files, hash, verify || signed(files, keys), previous, added, addedHosts, source)
}

internal fun readPackage(bytes: ByteArray, appVersion: Int, installed: List<InstalledTool>, seen: Map<String, Long> = emptyMap(), source: String = "file",
    keys: List<TrustKey> = ToolKeys, verify: Boolean = !ToolVerification.off): Review {
    if (bytes.size > MAX_PACKAGE_BYTES) problem(R.string.ctool_too_big)
    return reviewOf(unzipTool(bytes), appVersion, installed, seen, source, keys, verify)
}

class ToolStore internal constructor(private val root: File, private val appVersion: Int, private val keys: List<TrustKey> = ToolKeys) {
    constructor(context: Context) : this(File(context.filesDir, "tools"), app.absentmotion.BuildConfig.VERSION_CODE)

    private val seenFile = File(root, ".seen.json")

    fun list(): List<InstalledTool> = (root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()).mapNotNull(::load).sortedBy { it.manifest.name.lowercase() }

    private fun load(folder: File): InstalledTool? = runCatching {
        val record = JSONObject(File(folder, "record.json").readText())
        val dir = File(folder, "files")
        val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile }.associate { it.name to it.readBytes() }
        checkFiles(files)
        val manifest = parseManifest(files.getValue("tool.json").decodeToString(), Int.MAX_VALUE)
        val hash = packageHash(files)
        if (SignedCache.size > 256) SignedCache.clear()
        val signed = SignedCache.getOrPut(hash + keys.joinToString { it.id }) { signed(files, keys) }
        val perms = record.getJSONArray("perms").let { a -> List(a.length()) { a.getString(it) } }.mapNotNull { id -> Perm.entries.firstOrNull { it.id == id } }.toSet()
        val hosts = record.getJSONArray("hosts").let { a -> List(a.length()) { a.getString(it) } }
        InstalledTool(folder.name, manifest, folder, hash, signed, record.getString("hash"), perms, hosts, record.optBoolean("enabled", true),
            record.optBoolean("revoked", false), record.optString("source", "file"))
            .takeIf { toolKey(manifest) == folder.name }
    }.getOrNull()

    fun find(key: String): InstalledTool? {
        if (key.isEmpty() || key.startsWith(".") || key != File(key).name) return null
        return File(root, key).takeIf { it.isDirectory }?.let(::load)?.takeIf { it.key == key }
    }

    fun seen(): Map<String, Long> = runCatching {
        val json = JSONObject(seenFile.readText())
        json.keys().asSequence().associateWith { json.getLong(it) }
    }.getOrDefault(emptyMap())

    private fun remember(key: String, version: Long) {
        val all = seen().toMutableMap()
        if ((all[key] ?: 0L) >= version) return
        all[key] = version
        root.mkdirs()
        app.absentmotion.library.writeAtomically(seenFile, JSONObject(all as Map<*, *>).toString(), sync = false)
    }

    fun review(bytes: ByteArray, source: String): Review = readPackage(bytes, appVersion, list(), seen(), source, keys)

    suspend fun review(context: Context, uri: Uri): Review = withContext(Dispatchers.IO) {
        if (!ToolVerification.off) problem(R.string.ctool_community_only)
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 shl 10)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_PACKAGE_BYTES) problem(R.string.ctool_too_big)
            }
            out.toByteArray()
        } ?: problem(R.string.ctool_bad_zip)
        review(bytes, "file")
    }

    fun install(review: Review): InstalledTool {
        requireSigned(review.files, keys)
        root.mkdirs()
        val key = toolKey(review.manifest)
        val staging = File(root, ".new-$key").apply { deleteRecursively(); mkdirs() }
        val dir = File(staging, "files").apply { mkdirs() }
        review.files.forEach { (name, bytes) ->
            require(allowedFile(name))
            File(dir, name).writeBytes(bytes)
        }
        writeRecord(staging, review.hash, review.manifest.perms, review.manifest.hosts, enabled = true, revoked = false, source = review.source)
        val target = File(root, key)
        val old = File(root, ".old-$key")
        old.deleteRecursively()
        if (target.exists() && !target.renameTo(old)) { staging.deleteRecursively(); problem(R.string.ctool_write_failed) }
        if (!staging.renameTo(target)) { old.renameTo(target); staging.deleteRecursively(); problem(R.string.ctool_write_failed) }
        old.deleteRecursively()
        remember(key, review.manifest.version)
        return load(target) ?: problem(R.string.ctool_write_failed)
    }

    private fun writeRecord(folder: File, hash: String, perms: Set<Perm>, hosts: List<String>, enabled: Boolean, revoked: Boolean, source: String) {
        app.absentmotion.library.writeAtomically(File(folder, "record.json"), JSONObject().apply {
            put("hash", hash)
            put("perms", JSONArray(perms.map { it.id }))
            put("hosts", JSONArray(hosts))
            put("enabled", enabled)
            put("revoked", revoked)
            put("source", source)
        }.toString(), sync = false)
    }

    fun setEnabled(tool: InstalledTool, enabled: Boolean) {
        writeRecord(tool.folder, tool.approvedHash, tool.approvedPerms, tool.approvedHosts, enabled, tool.revoked, tool.source)
    }

    fun revoke(hashes: Set<String>): List<InstalledTool> = list().filter { it.hash in hashes && !it.revoked }.onEach {
        writeRecord(it.folder, it.approvedHash, it.approvedPerms, it.approvedHosts, false, true, it.source)
    }

    fun remove(tool: InstalledTool, dataRoot: File) {
        remember(tool.key, tool.manifest.version)
        File(root, tool.key).deleteRecursively()
        File(dataRoot, tool.key).deleteRecursively()
    }
}
