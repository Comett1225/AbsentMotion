package android.system

import kotlinx.cinterop.alloc
import kotlinx.cinterop.ptr

import java.io.FileDescriptor

class StructTimespec(@JvmField val tv_sec: Long, @JvmField val tv_nsec: Long)
class StructStat(@JvmField val st_size: Long, @JvmField val st_mode: Int, @JvmField val st_mtime: Long, @JvmField val st_dev: Long = 0, @JvmField val st_ino: Long = 0) {
    @JvmField val st_mtim = StructTimespec(st_mtime, 0)
}
class ErrnoException(val functionName: String, val errno: Int) : Exception("$functionName failed: $errno")

object Os {
    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
    fun fstat(fd: FileDescriptor): StructStat = kotlinx.cinterop.memScoped {
        val st = alloc<platform.posix.stat>()
        if (platform.posix.fstat(fd.fd, st.ptr) != 0) throw ErrnoException("fstat", platform.posix.errno)
        StructStat(st.st_size, st.st_mode.toInt(), st.st_mtimespec.tv_sec, st.st_dev.toLong(), st.st_ino.toLong())
    }
    fun pread(fd: FileDescriptor, bytes: ByteArray, offset: Int, count: Int, position: Long): Int = throw ErrnoException("pread", 38)
    fun pwrite(fd: FileDescriptor, bytes: ByteArray, offset: Int, count: Int, position: Long): Int = throw ErrnoException("pwrite", 38)
    fun setenv(name: String, value: String, overwrite: Boolean) {
        platform.posix.setenv(name, value, if (overwrite) 1 else 0)
    }
}

object OsConstants {
    const val S_IFMT = 0xF000
    const val S_IFREG = 0x8000
}
