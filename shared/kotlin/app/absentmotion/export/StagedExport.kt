package app.absentmotion.export

import app.absentmotion.platform.Context
import app.absentmotion.platform.Uri
import app.absentmotion.model.mediaUris
import app.absentmotion.model.writeUtf8
import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

class StagedExport(val file: File, val uri: Uri, val name: String, val ext: String, val mime: String)

object StagedExports {
    fun key(scene: app.absentmotion.model.Scene, settings: ExportSettings, kind: ExportKind, frame: Int, effects: Long = 0L, media: String = ""): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(value: Int) {}
            override fun write(bytes: ByteArray, offset: Int, length: Int) {}
        }
        DigestOutputStream(sink, hash).writeUtf8 { out ->
            scene.node.with("modifiedTime", null).writeXml(out)
            out.append('\n').append(settings.toString()).append('\n').append(kind.toString())
            if (kind == ExportKind.Frame || kind == ExportKind.FrameAs) out.append("@$frame")
            out.append("\n${app.absentmotion.BuildConfig.VERSION_CODE}:$effects\n")
            for (offset in media.indices step 8192) out.write(media, offset, minOf(8192, media.length - offset))
        }
        return hash.digest().take(16).joinToString("") { "%02x".format(it) }
    }

    fun mediaVersions(scene: app.absentmotion.model.Scene, version: (String) -> String?): String =
        scene.node.mediaUris().sorted().joinToString("\n") { "$it ${version(it)}" }

    fun find(context: Context, key: String, name: String, ext: String, mime: String): StagedExport? {
        val dir = app.absentmotion.platform.stagedExportDir(context) ?: return null
        val file = File(dir, "$key.$ext").takeIf { it.isFile && it.length() > 0 } ?: return null
        return StagedExport(file, app.absentmotion.platform.stagedExportUri(context, file), name, ext, mime)
    }

    fun storage(context: Context): ExportSpace? = app.absentmotion.platform.stagedExportDir(context)?.let { exportSpaceAt(it) }

    fun store(context: Context, key: String): ExportStore? = app.absentmotion.platform.stagedExportDir(context)?.let { StageStore(context.applicationContext, it, key) }

    fun savedWhere(file: File, name: String, exists: (String) -> Boolean): String? {
        val lines = File(file.path + ".saved").takeIf { it.isFile }?.readLines() ?: return null
        return lines.takeIf { it.size >= 3 && it[0] == name && exists(it[1]) }?.drop(2)?.joinToString("\n")
    }

    fun markSaved(file: File, name: String, uri: String, where: String) = File(file.path + ".saved").writeText("$name\n$uri\n$where")

    fun markChecked(file: File, verification: Verification?) = File(file.path + ".checked").writeText(when {
        verification == null -> "none"
        !verification.ok -> "failed"
        verification.unchecked -> "unchecked"
        else -> "ok"
    })

    fun reusable(file: File): Boolean = File(file.path + ".checked").takeIf { it.isFile }?.readText().let { it != null && it != "failed" }

    fun checkedBefore(file: File): Verification? =
        if (File(file.path + ".checked").takeIf { it.isFile }?.readText() == "unchecked") Verification(emptyList(), 0, null, null, 0, unchecked = true) else null

    fun savesByItself(screenOpen: Boolean, watched: Boolean): Boolean = !screenOpen || !watched

    fun save(context: Context, staged: StagedExport, store: ExportStore): Uri =
        store.save(null, "${staged.name}.${staged.ext}", staged.mime) { out -> staged.file.inputStream().use { it.copyTo(out) } }
}

private class StageStore(private val context: Context, private val dir: File, private val key: String) : ExportStore {
    override fun storage(mime: String): ExportSpace = exportSpaceAt(dir)

    override fun open(folder: String?, name: String, mime: String): OpenExport {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val ext = name.substringAfterLast('.', "mp4")
        val part = File(dir, "$key.$ext.part")
        val file = RandomAccessFile(part, "rw")
        return OpenExport(file.fd, file::close, {
            val done = File(dir, "$key.$ext")
            if (!part.renameTo(done)) throw ExportError(app.absentmotion.i18n.txt(app.absentmotion.R.string.export_error_create, name, dir.path))
            app.absentmotion.platform.stagedExportUri(context, done)
        }, { part.delete() })
    }

    override fun save(folder: String?, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
        val file = open(folder, name, mime)
        try {
            java.io.FileOutputStream(file.fd).let(write)
            return file.publish()
        } catch (t: Throwable) {
            file.discard()
            throw t
        }
    }

    override fun delete(uri: Uri) { dir.listFiles()?.forEach { it.delete() } }

    override fun sequenceFolder(name: String, mime: String): String = name
}
