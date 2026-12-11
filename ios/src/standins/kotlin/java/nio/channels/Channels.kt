@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package java.nio.channels

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.SEEK_CUR
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lseek
import platform.posix.pread
import platform.posix.pwrite

class FileChannel internal constructor(private val fd: Int, private val owner: Closeable? = null) : Closeable {
    enum class MapMode { READ_ONLY, READ_WRITE, PRIVATE }

    fun position(): Long = lseek(fd, 0, SEEK_CUR)
    fun position(newPosition: Long): FileChannel = apply { lseek(fd, newPosition, SEEK_SET) }
    fun size(): Long {
        val here = lseek(fd, 0, SEEK_CUR)
        val end = lseek(fd, 0, SEEK_END)
        lseek(fd, here, SEEK_SET)
        return end
    }

    fun truncate(size: Long): FileChannel = apply { ftruncate(fd, size) }
    fun force(metaData: Boolean) {
        fsync(fd)
    }

    fun read(dst: ByteBuffer): Int {
        val n = read(dst, position())
        if (n > 0) position(position() + n)
        return n
    }

    fun read(dst: ByteBuffer, at: Long): Int {
        val len = dst.remaining()
        if (len == 0) return 0
        val n = dst.array().usePinned { pread(fd, it.addressOf(dst.arrayOffset() + dst.position()), len.convert(), at) }
        if (n < 0) throw IOException("read failed")
        if (n == 0L) return -1
        dst.position(dst.position() + n.toInt())
        return n.toInt()
    }

    fun write(src: ByteBuffer): Int {
        val n = write(src, position())
        position(position() + n)
        return n
    }

    fun write(src: ByteBuffer, at: Long): Int {
        val len = src.remaining()
        if (len == 0) return 0
        val n = src.array().usePinned { pwrite(fd, it.addressOf(src.arrayOffset() + src.position()), len.convert(), at) }
        if (n < 0) throw IOException("write failed")
        src.position(src.position() + n.toInt())
        return n.toInt()
    }

    fun map(mode: MapMode, position: Long, size: Long): MappedByteBuffer {
        val bytes = ByteArray(size.toInt())
        bytes.usePinned { pread(fd, it.addressOf(0), size.convert(), position) }
        return MappedByteBuffer(bytes) { data -> if (mode == MapMode.READ_WRITE) data.usePinned { pwrite(fd, it.addressOf(0), data.size.convert(), position) } }
    }

    fun transferTo(position: Long, count: Long, target: FileChannel): Long {
        val buffer = ByteBuffer.allocate(minOf(count, 1L shl 20).toInt().coerceAtLeast(1))
        val n = read(buffer, position)
        if (n <= 0) return 0
        buffer.flip()
        return target.write(buffer).toLong()
    }

    override fun close() {
        owner?.close()
    }
}
