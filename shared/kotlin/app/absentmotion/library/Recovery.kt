package app.absentmotion.library

import app.absentmotion.model.Scene
import java.io.File

data class RecoveryOffer(val id: String, val title: String, internal val scene: Scene)

class Recovery(private val dir: File) {
    fun file(id: String) = dir.child("$id.xml")

    @Synchronized
    fun write(id: String, xml: String) = writeAtomically(file(id), xml, sync = false)

    @Synchronized
    fun write(id: String, scene: Scene) = writeAtomically(file(id), sync = false, write = scene::writeXml)

    @Synchronized
    fun clear(id: String) {
        file(id).delete()
    }

    fun pending(store: ProjectStore): RecoveryOffer? {
        for (found in dir.listFiles { f -> f.extension == "xml" }.orEmpty().sortedByDescending { it.lastModified() }) {
            val id = found.nameWithoutExtension
            if (!store.exists(id)) {
                clear(id)
                continue
            }
            val scene = try {
                found.bufferedReader().use { Scene.parse(it) }
            } catch (e: java.io.IOException) {
                continue
            } catch (e: OutOfMemoryError) {
                continue
            } catch (e: Exception) {
                if (runCatching { store.versions.keepDamaged(id, found) }.isSuccess) clear(id)
                continue
            }
            if (runCatching { sameSceneFiles(store.sceneFile(id), found) }.getOrDefault(false)) {
                clear(id)
                continue
            }
            return RecoveryOffer(id, scene.title, scene)
        }
        return null
    }

    fun restore(store: ProjectStore, offer: RecoveryOffer) {
        store.snapshot(offer.id)
        store.save(offer.id, offer.scene)
        clear(offer.id)
    }

    fun discard(store: ProjectStore, offer: RecoveryOffer) {
        store.versions.snapshot(offer.id, offer.scene)
        clear(offer.id)
    }
}

internal const val StaleTempMs = 24 * 60 * 60 * 1000L
internal const val ImportMarker = "importing.part"
private const val CacheKeepMs = 30L * 24 * 60 * 60 * 1000
private const val CommunityCacheBytes = 128L shl 20
private const val PresetCacheBytes = 64L shl 20
private const val HttpCacheBytes = 128L shl 20

private val TempTargets = setOf(
    "xml", "mp4", "mov", "m4v", "mkv", "webm", "avi", "png", "jpg", "jpeg", "webp", "gif", "svg",
    "glb", "gltf", "obj", "mtl", "ttf", "otf", "mp3", "m4a", "wav", "flac", "ogg", "aac", "json", "bin",
)

private fun appTemp(name: String): Boolean {
    if (name.startsWith("keep-") || name.startsWith("copy-") || name.startsWith("restore-")) return true
    val base = when {
        name.endsWith(".part") -> name.dropLast("part".length + 1)
        name.endsWith(".tmp") -> name.dropLast("tmp".length + 1)
        else -> return false
    }
    return base.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in TempTargets
}

private fun sweepCache(dir: File, limit: Long, now: Long): Int {
    if (!dir.isDirectory) return 0
    val files = dir.walkTopDown().filter { it.isFile }.toList()
    var removed = 0
    var total = 0L
    for (file in files) {
        if (now - file.lastModified() > CacheKeepMs) {
            if (file.delete()) removed++ else total += file.length()
        } else total += file.length()
    }
    if (total > limit) {
        for (file in files.filter { it.exists() }.sortedBy { it.lastModified() }) {
            if (total <= limit) break
            val size = file.length()
            if (file.delete()) {
                total -= size
                removed++
            }
        }
    }
    dir.walkTopDown().sortedByDescending { it.path.length }.filter { it.isDirectory && it != dir }.forEach { it.delete() }
    return removed
}

internal fun sweepStaleTemps(files: File, cache: File, now: Long = System.currentTimeMillis()): Int {
    val stamp = File(cache, "storage-temp-sweep")
    if (stamp.isFile && now - stamp.lastModified() in 0L..StaleTempMs) return 0
    var removed = 0
    fun old(f: File) = now - f.lastModified() > StaleTempMs
    File(files, "media").listFiles { f -> f.isDirectory }.orEmpty().forEach { dir ->
        val marker = File(dir, ImportMarker)
        if (marker.isFile && old(marker)) {
            if (File(files, "projects/${dir.name}.xml").exists()) marker.delete() else if (dir.deleteRecursively()) removed++
        }
    }
    for (name in listOf("projects", "recovery", "media", "templates", "presets", "fonts/imported")) {
        File(files, name).walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.name.endsWith(".tmp") || it.name.endsWith(".part")) && appTemp(it.name) && old(it) }
            .forEach { if (it.delete()) removed++ }
    }
    File(files, "restore-staging").takeIf { it.exists() && old(it) }?.let { if (it.deleteRecursively()) removed++ }
    cache.listFiles { f -> f.isFile && (f.name.startsWith("ai-") || f.name.startsWith("probe-")) && old(f) }.orEmpty().forEach { if (it.delete()) removed++ }
    for ((name, limit) in mapOf("community/thumbs" to CommunityCacheBytes, "presets" to PresetCacheBytes, "http" to HttpCacheBytes)) {
        removed += sweepCache(File(cache, name), limit, now)
    }
    File(cache, "downloader-work").takeIf { it.isDirectory && old(it) }?.let { if (it.deleteRecursively()) removed++ }
    runCatching { cache.mkdirs(); stamp.writeText(now.toString()) }
    return removed
}

class RecoveryHandler private constructor(private val recovery: Recovery, private val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    @Volatile var current: () -> Pair<String, Scene>? = { null }

    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            current()?.let { (id, xml) -> recovery.write(id, xml) }
        } catch (_: Throwable) {
        }
        previous?.uncaughtException(thread, error)
    }

    companion object {
        fun install(recovery: Recovery, current: () -> Pair<String, Scene>?): RecoveryHandler {
            val existing = Thread.getDefaultUncaughtExceptionHandler()
            val handler = existing as? RecoveryHandler ?: RecoveryHandler(recovery, existing).also { Thread.setDefaultUncaughtExceptionHandler(it) }
            handler.current = current
            return handler
        }
    }
}
