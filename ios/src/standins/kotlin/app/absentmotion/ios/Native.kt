package app.absentmotion.ios

import android.net.Uri
import java.io.File
import kotlinx.coroutines.launch

interface IosNative {
    fun pickMedia(kind: Int, limit: Int, inbox: String, done: (List<String>) -> Unit)
    fun pickFiles(types: List<String>, multiple: Boolean, inbox: String, done: (List<String>) -> Unit)
    fun pickFolder(done: (String?) -> Unit)
    fun camera(inbox: String, done: (String?, Int) -> Unit)
    fun pickMusic(inbox: String, done: (List<String>) -> Unit)
    fun micAccess(): Int
    fun askMic(done: () -> Unit)
    fun recordStart(path: String): Boolean
    fun recordPeak(): Float
    fun recordStop()
    fun videoPlayer(path: String): platform.UIKit.UIViewController
    fun releasePlayer(controller: platform.UIKit.UIViewController)
    fun gifView(path: String): platform.UIKit.UIView
    fun openBookmark(bookmark: String): List<String>
    fun closeBookmark(path: String)
    fun photosAccess(): Int
    fun askPhotos(done: (Int) -> Unit)
    fun morePhotos(done: () -> Unit)
    fun galleryList(): List<String>
    fun galleryThumb(id: String, side: Int, path: String): Boolean
    fun galleryFile(id: String, dir: String): String?
    fun share(paths: List<String>)
    fun saveToPhotos(path: String, done: (String?) -> Unit)
    fun openSettings()
    fun exportStarted()
    fun exportGpuPaused(): Boolean
    fun speechVoices(): List<String>
    fun speak(text: String, voice: String, rate: Float, pitch: Float)
    fun speechToFile(text: String, voice: String, rate: Float, pitch: Float, path: String, done: (Boolean) -> Unit)
    fun stopSpeaking()
    fun toggle(on: Boolean, tint: Long, change: (Boolean) -> Unit): platform.UIKit.UIView
    fun setToggle(view: platform.UIKit.UIView, on: Boolean, enabled: Boolean, tint: Long)
    fun qrCodes(path: String): List<String>
    fun menuButton(label: String, titles: List<String>, symbols: List<String>, parents: List<Int>, picked: (Int) -> Unit): platform.UIKit.UIView
    fun setMenu(view: platform.UIKit.UIView, titles: List<String>, symbols: List<String>, parents: List<Int>, picked: (Int) -> Unit)
}

object IosPick {
    private val native: IosNative? get() = IosHost.native

    private fun inbox(): File = File(IosOs.cacheDir, "picked/" + java.util.UUID.randomUUID()).also { it.mkdirs() }

    private fun deliver(done: (List<Uri>) -> Unit): (List<String>) -> Unit = { paths -> Main.post { done(paths.map { Uri.fromFile(File(it)) }) } }

    fun media(kind: Int, multiple: Boolean, done: (List<Uri>) -> Unit) = media(kind, if (multiple) 0 else 1, done)

    fun media(kind: Int, limit: Int, done: (List<Uri>) -> Unit) {
        native?.pickMedia(kind, limit, inbox().path, deliver(done)) ?: done(emptyList())
    }

    fun music(done: (List<Uri>) -> Unit) {
        native?.pickMusic(inbox().path, deliver(done)) ?: done(emptyList())
    }

    fun camera(done: (File?, Int) -> Unit) {
        native?.camera(inbox().path) { path, kind -> Main.post { done(path?.let(::File), kind) } } ?: done(null, -1)
    }

    fun files(types: List<String>, multiple: Boolean, done: (List<Uri>) -> Unit) {
        native?.pickFiles(types, multiple, inbox().path, deliver(done)) ?: done(emptyList())
    }

    fun forgetOld() {
        val stale = System.currentTimeMillis() - 24 * 3_600_000L
        listOf("picked", "gallery", "opened").forEach { kind -> File(IosOs.cacheDir, kind).listFiles()?.filter { it.lastModified() < stale }?.forEach { it.deleteRecursively() } }
    }
}

object IosGalleryAccess {
    const val Full = 3
    const val Limited = 2

    fun level(): Int = IosHost.native?.photosAccess() ?: 0

    fun granted(permission: String): Boolean = when (permission) {
        android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.READ_EXTERNAL_STORAGE -> level() == Full
        android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED -> level() >= Limited
        android.Manifest.permission.RECORD_AUDIO -> IosHost.native?.micAccess() == 2
        android.Manifest.permission.READ_MEDIA_AUDIO -> true
        else -> false
    }

    fun ask(permissions: Array<String>, done: (Map<String, Boolean>) -> Unit) {
        val photos = permissions.any { it.startsWith("android.permission.READ_MEDIA_") || it == android.Manifest.permission.READ_EXTERNAL_STORAGE }
        val answer = { done(permissions.associateWith(::granted)) }
        val native = IosHost.native
        if (native == null) { answer(); return }
        val askPhotosNext = {
            when {
                !photos -> Main.post(answer)
                level() == Limited -> native.morePhotos { Main.post(answer) }
                else -> native.askPhotos { Main.post(answer) }
            }
        }
        if (android.Manifest.permission.RECORD_AUDIO in permissions) native.askMic { askPhotosNext() }
        else askPhotosNext()
    }
}

object IosFolders {
    private val prefs get() = android.content.Desk.context.getSharedPreferences("folders", 0)
    private val open = LinkedHashMap<String, String>()
    private val visual = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "svg")
    private val videos = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp")

    private fun bookmarks(): Set<String> = prefs.getStringSet("bookmarks", emptySet()).orEmpty()

    fun start() {
        val native = IosHost.native ?: return
        app.absentmotion.media.MediaLibrarySource.linkedMedia = { listVisual() }
        val saved = bookmarks()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val opened = saved.mapNotNull { b -> native.openBookmark(b).takeIf { it.isNotEmpty() }?.let { b to it } }
            synchronized(open) { opened.forEach { (b, found) -> open[found.getOrElse(1) { b }] = found[0] } }
            val stale = opened.filter { it.second.size > 1 }
            if (stale.isNotEmpty()) prefs.edit().putStringSet("bookmarks", bookmarks() - stale.map { it.first }.toSet() + stale.map { it.second[1] }).apply()
            if (opened.isNotEmpty()) Main.post { app.absentmotion.media.MediaLibrarySource.revision.value++ }
        }
    }

    fun link() {
        IosHost.native?.pickFolder { bookmark ->
            val path = bookmark?.let { IosHost.native?.openBookmark(it)?.firstOrNull() } ?: return@pickFolder
            synchronized(open) { open[bookmark] = path }
            prefs.edit().putStringSet("bookmarks", bookmarks() + bookmark).apply()
            Main.post { app.absentmotion.media.MediaLibrarySource.revision.value++ }
        }
    }

    fun folders(): List<String> = synchronized(open) { open.values.toList() }

    fun unlink(path: String) {
        val gone = synchronized(open) { open.filterValues { it == path }.keys.toList().onEach { open.remove(it) } }
        prefs.edit().putStringSet("bookmarks", bookmarks() - gone.toSet()).apply()
        if (gone.isNotEmpty()) IosHost.native?.closeBookmark(path)
        app.absentmotion.media.MediaLibrarySource.revision.value++
    }

    private fun listVisual(): List<app.absentmotion.media.DeviceMedia> = folders().flatMap { folder ->
        File(folder).walkTopDown().maxDepth(4).filter { it.isFile && it.extension.lowercase() in visual }.map {
            val ext = it.extension.lowercase()
            app.absentmotion.media.DeviceMedia(Uri.fromFile(it), it.name, folder, File(folder).name, ext in videos, 0L, it.lastModified() / 1000, it.lastModified() / 1000, svg = ext == "svg")
        }.toList()
    }
}

object IosExports {
    private fun files(result: app.absentmotion.export.ExportResult) = result.uris.mapNotNull { it.toFile()?.takeIf(File::isFile) }

    private fun tell(text: String) = Main.post { android.widget.Toast.makeText(android.content.Desk.context, text, android.widget.Toast.LENGTH_LONG).show() }

    fun share(result: app.absentmotion.export.ExportResult) {
        val native = IosHost.native ?: return
        val context = android.content.Desk.context
        if (result.uris.size > app.absentmotion.platform.MAX_SHARED_PICTURES) return tell(context.getString(app.absentmotion.R.string.export_share_too_many, result.where))
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val paths = files(result).map { it.path }
            if (paths.isEmpty()) tell(context.getString(app.absentmotion.R.string.editor_missing_media, result.uris.mapNotNull { it.lastPathSegment }.joinToString("\n")))
            else native.share(paths)
        }
    }

    fun toPhotos(result: app.absentmotion.export.ExportResult) {
        if (result.uris.size != 1 || !result.mime.startsWith("video/") && !result.mime.startsWith("image/")) return
        val native = IosHost.native ?: return
        for (file in files(result)) native.saveToPhotos(file.path) { problem ->
            android.util.Log.i("AMExport", "Photos: ${problem ?: "saved"} ${file.name}")
            val where = if (problem == null) "Photos" else "AbsentMotion/Exports"
            Main.post { android.widget.Toast.makeText(android.content.Desk.context, android.content.Desk.context.getString(app.absentmotion.R.string.compress_saved_to, where), android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
}
