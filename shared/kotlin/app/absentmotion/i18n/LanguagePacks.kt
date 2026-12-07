package app.absentmotion.i18n

import app.absentmotion.platform.Context
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

object LanguagePacks {
    private const val MAX_FILE_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
    private const val MAX_FILES = 4096

    private fun root(context: Context) = File(context.filesDir, "lang")

    private fun resolve(context: Context, tag: String, path: String): File? = runCatching {
        val rootDir = root(context).canonicalFile
        val base = File(rootDir, tag).canonicalFile
        if (base.parentFile != rootDir) null
        else {
            val target = File(base, path).canonicalFile
            val inside = base.path + File.separator
            target.takeIf { it.path.startsWith(inside) && it.isFile }
        }
    }.getOrNull()

    fun file(context: Context, tag: String, path: String): File? = resolve(context, tag, path)

    fun open(context: Context, tag: String, path: String): InputStream = file(context, tag, path)?.inputStream() ?: context.assets.open(path)

    @Synchronized
    fun prepare(context: Context, tag: String): Boolean = runCatching {
        if (tag == "en") return true
        val pack = runCatching { context.assets.open("langpacks/$tag.pack") }.getOrNull() ?: return true
        DataInputStream(GZIPInputStream(pack.buffered())).use { input ->
            val stamp = input.readUTF()
            val dir = root(context)
            val done = File(dir, tag)
            val mark = File(dir, "$tag.stamp")
            val backup = File(dir, "$tag.old")
            if (!done.exists() && backup.isDirectory) backup.renameTo(done)
            if (done.isDirectory && runCatching { mark.readText() }.getOrNull() == stamp) {
                backup.deleteRecursively()
                return true
            }
            dir.mkdirs()
            val temp = File(dir, "$tag.part").apply { deleteRecursively() }
            val inside = temp.canonicalPath + File.separator
            var total = 0L
            var files = 0
            while (true) {
                val path = input.readUTF()
                if (path.isEmpty()) break
                check(++files <= MAX_FILES)
                val target = File(temp, path)
                check(target.canonicalPath.startsWith(inside))
                val length = input.readInt()
                check(length in 0..MAX_FILE_BYTES)
                total += length
                check(total <= MAX_TOTAL_BYTES)
                val bytes = ByteArray(length)
                input.readFully(bytes)
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            if (done.exists()) {
                backup.deleteRecursively()
                check(done.renameTo(backup))
            }
            if (!temp.renameTo(done)) {
                backup.renameTo(done)
                check(false)
            }
            mark.writeText(stamp)
            backup.deleteRecursively()
        }
        true
    }.getOrDefault(false)
}
