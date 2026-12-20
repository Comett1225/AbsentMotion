package app.absentmotion.export

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import app.absentmotion.R
import app.absentmotion.desk.DeskOs
import app.absentmotion.i18n.AppText
import app.absentmotion.i18n.txt
import app.absentmotion.pc.engine.DesktopNative
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap

class MediaStoreExport(context: Context) : ExportStore {
    private fun <T> withPendingLock(block: () -> T): T = synchronized(Lock) {
        val lockFile = File(pending.parentFile ?: android.content.Desk.context.filesDir, "export-pending.lock")
        lockFile.parentFile?.mkdirs()
        RandomAccessFile(lockFile, "rw").use { raf ->
            val lock = raf.channel.lock()
            try {
                block()
            } finally {
                runCatching { lock.release() }
            }
        }
    }

    private fun parsePending(line: String): Pair<Long?, String> {
        val tab = line.indexOf('\t')
        if (tab <= 0) return null to line
        val pid = line.substring(0, tab).toLongOrNull() ?: return null to line
        return pid to line.substring(tab + 1)
    }

    private fun pidAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    fun discardAbandoned() {
        val stale = System.currentTimeMillis() - 3_600_000L
        withPendingLock {
            val listed = if (pending.exists()) pending.readLines().filter { it.isNotBlank() }.map(::parsePending) else emptyList()
            val alive = listed.filter { (pid, path) -> path in mine || (pid != null && pidAlive(pid)) }.map { it.second }.toSet()
            val left = listed.filter { (pid, path) ->
                if (path in alive) true
                else {
                    val f = File(path)
                    if (!f.exists()) false
                    else if (pid == null && f.lastModified() >= stale) true
                    else !(f.name.endsWith(".part") && f.delete())
                }
            }
            if (left.isEmpty()) pending.delete()
            else pending.writeText(left.joinToString("\n", postfix = "\n") { (pid, path) -> if (pid != null) "$pid\t$path" else path })
            val busy = (mine + alive).mapNotNull { File(it).absoluteFile.parentFile }.toSet()
            listed.filter { (pid, path) -> path !in alive && (pid != null || File(path).let { !it.exists() || it.lastModified() < stale }) }
                .mapNotNull { File(it.second).absoluteFile.parentFile }.distinct().filter { it !in busy }.forEach { dir ->
                    dir.listFiles()?.filter { it.isFile && it.name.startsWith(".part-") && (it.lastModified() < stale || alive.isEmpty()) }?.forEach { it.delete() }
                }
        }
        File(android.content.Desk.context.cacheDir, "export").listFiles()?.filter { it.isFile && it.lastModified() < stale }?.forEach { it.delete() }
    }

    private val pending get() = File(android.content.Desk.context.filesDir, "export-pending.txt")

    private fun note(path: String, open: Boolean) = runCatching {
        withPendingLock {
            if (open) {
                mine += path
                pending.parentFile?.mkdirs()
                pending.appendText("${ProcessHandle.current().pid()}\t$path\n")
            } else {
                mine -= path
                val left = if (pending.exists()) pending.readLines().filter { it.isNotBlank() && parsePending(it).second != path } else emptyList()
                if (left.isEmpty()) pending.delete() else pending.writeText(left.joinToString("\n", postfix = "\n"))
            }
        }
    }

    private companion object {
        val Lock = Any()
        val mine = HashSet<String>()
        val moved = ConcurrentHashMap<File, File>()
    }

    private fun preferred(root: String): File {
        System.getProperty("am.exports")?.let { return File(it).resolve(root) }
        val known = if (DeskOs.windows) DesktopNative.exportFolder(root) else null
        return known?.let(::File) ?: Environment.getExternalStorageDirectory().resolve(root)
    }

    private fun base(mimeOrRoot: String): File = preferred(rootFor(mimeOrRoot)).let { moved[it] ?: it }

    private fun dir(base: File, folder: String?): File {
        val root = base.resolve(AppFolder)
        return if (folder == null) root else root.resolve(folder)
    }

    private fun dir(mime: String, folder: String?): File = dir(base(mime), folder)

    internal fun folder(mime: String): File = dir(mime, null)

    private fun space(dir: File) = exportSpaceAt(dir, app.absentmotion.platform.homeShort(dir.path), useParent = false)

    override fun storage(mime: String): ExportSpace {
        val dir = dir(mime, null)
        val existing = generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { it.exists() }
        return if (existing?.isDirectory == true) exportSpaceAt(existing, app.absentmotion.platform.homeShort(dir.path), useParent = false)
        else ExportSpace(app.absentmotion.platform.homeShort(dir.path), null)
    }

    private fun folderError(dir: File, error: IOException): ExportError {
        if (DeskOs.windows && error is AccessDeniedException) return ExportError(txt(R.string.export_error_windows_folder_access, dir.path), error)
        val reason = (error as? FileSystemException)?.reason ?: notFolder(dir)?.let { AppText.get(R.string.export_folder_not_folder, it.path) }
        return ExportError(if (reason == null) txt(R.string.export_error_folder, dir.path) else txt(R.string.library_text_value, AppText.get(R.string.export_error_folder, dir.path) + "\n" + reason), error)
    }

    private fun notFolder(dir: File): File? = generateSequence(dir.absoluteFile) { it.parentFile }
        .firstOrNull { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }?.takeUnless { it.isDirectory }

    override fun open(folder: String?, name: String, mime: String): OpenExport {
        val root = rootFor(mime)
        val preferred = preferred(root)
        val home = File(System.getProperty("user.home"))
        var failure: ExportError? = null
        val (dir, part) = listOfNotNull(moved[preferred], preferred, home.resolve(root), home.resolve(Environment.DIRECTORY_DOWNLOADS)).distinct().firstNotNullOfOrNull { base ->
            val dir = dir(base, folder)
            try {
                Files.createDirectories(dir.toPath())
                dir to File.createTempFile(".export-", ".part", dir).also { if (base == preferred) moved.remove(preferred) else moved[preferred] = base }
            } catch (e: IOException) {
                if (base == preferred) failure = folderError(dir, e)
                null
            }
        } ?: throw failure!!
        val access = try {
            space(dir).requireStorage()
            RandomAccessFile(part, "rw")
        } catch (e: IOException) {
            part.delete()
            if (e is StorageFullException) throw e
            throw ExportError(txt(R.string.export_error_create, name, dir.path), e)
        }
        note(part.path, true)
        tracked(access, part)
        return OpenExport(access.fd, { untrack(access) }, {
            var target = freeFile(dir, name)
            try {
                var attempts = 0
                while (true) {
                    try {
                        moveWaiting(part, target)
                        break
                    } catch (e: java.nio.file.FileAlreadyExistsException) {
                        if (++attempts >= 100) throw e
                        target = freeFile(dir, name)
                    }
                }
            } catch (e: IOException) {
                if (DeskOs.windows && e is AccessDeniedException) throw folderError(dir, e)
                throw ExportError(txt(R.string.export_error_write, name), e)
            }
            note(part.path, false)
            Uri.fromFile(target)
        }, { part.delete(); note(part.path, false) })
    }

    override fun save(folder: String?, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val file = open(folder, name, mime)
        return try {
            fdStream(file.fd).use(write)
            file.publish()
        } catch (t: Throwable) {
            file.discard()
            throw t
        }
    }

    override fun location(where: String): String {
        val first = where.substringBefore('/')
        if (DeskOs.windows || moved.containsKey(preferred(rootFor(first)))) return app.absentmotion.platform.homeShort(base(first).resolve(where.substringAfter('/', "")).path)
        val local = where.replaceFirst(first, rootFor(first))
        return if (local.startsWith("/")) local else "~/$local"
    }

    override fun delete(uri: Uri) { uri.toFile()?.delete() }

    override fun sequenceFolder(name: String, mime: String): String = freeFolder(dir(mime, null), name)

    private fun rootFor(mimeOrRoot: String): String = when {
        mimeOrRoot.startsWith("video/") || mimeOrRoot == Environment.DIRECTORY_MOVIES -> app.absentmotion.desk.DeskOs.videosFolder
        mimeOrRoot.startsWith("image/") || mimeOrRoot == Environment.DIRECTORY_PICTURES -> app.absentmotion.desk.DeskOs.picturesFolder
        mimeOrRoot.startsWith("audio/") || mimeOrRoot == Environment.DIRECTORY_MUSIC -> app.absentmotion.desk.DeskOs.musicFolder
        else -> app.absentmotion.desk.DeskOs.documentsFolder
    }
}

private val openExports = ConcurrentHashMap<java.io.FileDescriptor, Pair<File, RandomAccessFile>>()

private fun tracked(access: RandomAccessFile, file: File) { openExports[access.fd] = file to access }

private fun untrack(access: RandomAccessFile) {
    openExports.remove(access.fd)
    access.close()
}

internal fun exportDestinationDir(out: java.io.FileDescriptor): File? = openExports[out]?.first?.absoluteFile?.parentFile

internal fun adoptExport(out: java.io.FileDescriptor, finished: File): Boolean {
    val (file, access) = openExports[out] ?: return false
    if (!runCatching { Files.getFileStore(finished.toPath()) == Files.getFileStore(file.absoluteFile.parentFile.toPath()) }.getOrDefault(false)) return false
    access.close()
    try {
        Files.move(finished.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    } catch (e: IOException) {
        RandomAccessFile(file, "rw").use { copyInto(finished, it.fd) }
    }
    return true
}

internal fun moveWaiting(from: File, to: File) {
    var left = 40
    while (true) {
        try {
            Files.move(from.toPath(), to.toPath())
            return
        } catch (e: FileSystemException) {
            if (!DeskOs.windows || e is java.nio.file.NoSuchFileException || e is java.nio.file.FileAlreadyExistsException) throw e
            if (--left <= 0) {
                try { Files.copy(from.toPath(), to.toPath()) } catch (copy: java.nio.file.FileAlreadyExistsException) { throw e } catch (copy: IOException) { to.delete(); throw e }
                from.delete()
                return
            }
            Thread.sleep(250)
        }
    }
}

internal fun freeFile(dir: File, name: String): File {
    dir.mkdirs()
    val base = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
    return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) name else "$base ($it)$extension") }.first { !it.exists() }
}

class FolderExport(private val dir: File) : ExportStore {
    override fun storage(mime: String): ExportSpace = exportSpaceAt(dir, app.absentmotion.platform.homeShort(dir.path))

    override fun open(folder: String?, name: String, mime: String): OpenExport {
        val file = File(if (folder == null) dir else File(dir, folder), name)
        file.parentFile!!.mkdirs()
        val part = File.createTempFile(".export-", ".part", file.parentFile)
        val access = try {
            java.io.RandomAccessFile(part, "rw")
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
        tracked(access, part)
        return OpenExport(access.fd, { untrack(access) }, {
            try {
                Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                part.delete()
                throw ExportError(txt(R.string.export_error_write, name), e)
            }
            Uri.fromFile(file)
        }, { part.delete() })
    }

    override fun save(folder: String?, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val file = open(folder, name, mime)
        return try {
            fdStream(file.fd).use(write)
            file.publish()
        } catch (t: Throwable) {
            file.discard()
            throw t
        }
    }

    override fun delete(uri: Uri) { uri.toFile()?.delete() }

    override fun sequenceFolder(name: String, mime: String): String = freeFolder(dir, name)
}

fun freeSpace(): Long = ExportDebug.fakeFreeBytes.takeIf { it >= 0 } ?: minOf(
    StatFs(Environment.getExternalStorageDirectory().path).availableBytes,
    File(android.content.Desk.context.cacheDir, "export").also { it.mkdirs() }.usableSpace,
)

internal fun fdStream(fd: java.io.FileDescriptor): OutputStream = object : java.io.FilterOutputStream(java.io.FileOutputStream(fd)) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() = flush()
}

class BundleFolder(private val dir: File) : ExportStore {
    override fun open(folder: String?, name: String, mime: String): OpenExport {
        if (!dir.isDirectory) throw ExportError(txt(R.string.export_error_create, name, dir.path))
        val parent = if (folder == null) dir else File(dir, folder)
        val part = try {
            Files.createDirectories(parent.toPath())
            generateSequence { File(parent, "$name.${java.util.UUID.randomUUID().toString().take(8)}.part") }.take(8).firstOrNull { it.createNewFile() } ?: throw IOException(parent.path)
        } catch (t: Throwable) { throw ExportError(txt(R.string.export_error_create, name, parent.path), t) }
        val access = try { java.io.RandomAccessFile(part, "rw") } catch (t: Throwable) { part.delete(); throw ExportError(txt(R.string.export_error_create, name, parent.path), t) }
        tracked(access, part)
        return OpenExport(access.fd, { untrack(access) }, {
            val file = try {
                generateSequence { freeFile(parent, name) }.take(100).firstOrNull { it.createNewFile() } ?: throw IOException(name)
            } catch (e: IOException) {
                part.delete()
                throw ExportError(txt(R.string.export_error_create, name, parent.path), e)
            }
            try {
                Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                part.delete()
                file.delete()
                throw ExportError(txt(R.string.export_error_create, name, parent.path), e)
            }
            Uri.fromFile(file)
        }, { part.delete() })
    }

    override fun save(folder: String?, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val file = open(folder, name, mime)
        return try {
            fdStream(file.fd).use(write)
            file.publish()
        } catch (t: Throwable) {
            file.discard()
            throw t
        }
    }

    override fun location(where: String): String = app.absentmotion.platform.homeShort(dir.path)

    override fun storage(mime: String): ExportSpace =
        if (dir.isDirectory) exportSpaceAt(dir, location("")) else ExportSpace(location(""), null)

    override fun delete(uri: Uri) { uri.toFile()?.delete() }

    override fun sequenceFolder(name: String, mime: String): String = freeFolder(dir, name)
}
