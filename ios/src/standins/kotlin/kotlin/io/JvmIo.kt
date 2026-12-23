package kotlin.io

import java.io.File
import java.io.IOException

open class FileSystemException(val file: File, val other: File? = null, val reason: String? = null) : IOException(listOfNotNull(file.toString(), other?.let { " -> $it" }, reason?.let { ": $it" }).joinToString(""))
class NoSuchFileException(file: File, other: File? = null, reason: String? = null) : FileSystemException(file, other, reason)
class FileAlreadyExistsException(file: File, other: File? = null, reason: String? = null) : FileSystemException(file, other, reason)
class AccessDeniedException(file: File, other: File? = null, reason: String? = null) : FileSystemException(file, other, reason)

fun readLine(): String? = null

fun ByteArray.inputStream(): java.io.ByteArrayInputStream = java.io.ByteArrayInputStream(this)
fun ByteArray.inputStream(offset: Int, length: Int): java.io.ByteArrayInputStream = java.io.ByteArrayInputStream(this, offset, length)
fun String.byteInputStream(): java.io.ByteArrayInputStream = java.io.ByteArrayInputStream(encodeToByteArray())
fun String.reader(): java.io.StringReader = java.io.StringReader(this)

class FileTreeWalk(private val start: File, private val topDown: Boolean, private val depth: Int = Int.MAX_VALUE) : Sequence<File> {
    fun maxDepth(depth: Int): FileTreeWalk = FileTreeWalk(start, topDown, depth)
    private fun visit(file: File, level: Int): Sequence<File> = sequence {
        if (topDown) yield(file)
        if (level < depth && file.isDirectory) file.listFiles()?.sortedBy { it.name }?.forEach { yieldAll(visit(it, level + 1)) }
        if (!topDown) yield(file)
    }
    override fun iterator(): Iterator<File> = visit(start, 0).iterator()
}
