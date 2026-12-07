package app.absentmotion.library

import app.absentmotion.platform.Context
import java.io.File
import java.net.URI
import java.nio.file.Path

fun openableUri(uri: String): String {
    if (uri.substringBefore(':', "").lowercase() !in OPENABLE_SCHEMES) throw SecurityException("Not a local media address")
    return uri
}

private val OPENABLE_SCHEMES = setOf("content", "file")

internal fun modelFolder(uri: String): File? {
    if (!uri.startsWith("file:", ignoreCase = true)) return null
    return runCatching { File(URI(uri)).canonicalFile.parentFile }.getOrNull()?.takeIf { it.name.startsWith("model-") && it.isDirectory }
}

class MediaAccess private constructor(private val filesDir: File?, private val own: List<File> = emptyList()) {
    private val base: Path? = filesDir?.let { runCatching { it.canonicalFile.toPath() }.getOrNull() }
    private val owns: List<Path> = own.mapNotNull { runCatching { it.canonicalFile.toPath() }.getOrNull() }

    fun allows(uri: String): Boolean = allows(uri, app.absentmotion.platform.PlatformFeatures.userFiles)

    private fun allows(uri: String, userFiles: Boolean): Boolean {
        if (filesDir == null) return true
        return when (uri.substringBefore(':', "").lowercase()) {
            "content" -> uri.startsWith("content://", ignoreCase = true) && uri.substring("content://".length).substringBefore('/').isNotEmpty()
            "file" -> canonical(uri)?.let { path ->
                base?.let { inMediaFolder(it, path) } == true || owns.any { inside(it, path) } || userFiles && base?.let { !inside(it, path) } == true
            } == true
            else -> false
        }
    }

    fun defused(uri: String, userFiles: Boolean = app.absentmotion.platform.PlatformFeatures.userFiles): String =
        if (filesDir == null || uri.isEmpty() || uri.startsWith(BLOCKED) || allows(uri, userFiles)) uri else BLOCKED + uri

    fun imported(uri: String): String = if (filesDir != null && (uri.startsWith("content:", ignoreCase = true) || uri.startsWith("file:", ignoreCase = true))) BLOCKED + uri else defused(uri)

    fun importedFont(font: String): File? {
        if (filesDir == null || !font.startsWith("imported?")) return null
        val name = File(app.absentmotion.fonts.FontName.parse(font).family).name.takeIf(::safeSegment) ?: return null
        return File(filesDir, "fonts/imported/$name").takeIf { it.isFile }
    }

    companion object {
        private const val BLOCKED = "blocked-"

        val Unlimited = MediaAccess(null)

        fun forPhone(filesDir: File, vararg own: File?) = MediaAccess(filesDir, own.filterNotNull())

        fun forApp(context: Context): MediaAccess = forPhone(context.filesDir)

        private fun canonical(uri: String): Path? = try {
            File(URI(uri)).canonicalFile.toPath()
        } catch (e: Exception) {
            null
        }

        private fun inside(dir: Path, path: Path): Boolean = path.startsWith(dir) && path != dir

        private fun inMediaFolder(base: Path, path: Path): Boolean = try {
            val inside = if (path.startsWith(base) && path != base) base.relativize(path) else null
            when (inside?.getName(0)?.toString()) {
                "media" -> inside.nameCount > 1
                "templates" -> inside.nameCount > 3 && inside.getName(2).toString() == "media"
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }
}
