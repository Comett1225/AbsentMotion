package android.os

class ParcelFileDescriptor private constructor(val fileDescriptor: java.io.FileDescriptor, val statSize: Long) : java.io.Closeable {
    val fd: Int get() = fileDescriptor.rawFd
    fun detachFd(): Int {
        val out = fileDescriptor.fd
        if (out < 0) throw IllegalStateException("Descriptor already closed or detached")
        fileDescriptor.fd = -1
        return out
    }
    override fun close() {
        val raw = fileDescriptor.fd
        if (raw >= 0) {
            fileDescriptor.fd = -1
            platform.posix.close(raw)
        }
    }

    companion object {
        const val MODE_READ_ONLY = 0x10000000
        const val MODE_WRITE_ONLY = 0x20000000
        const val MODE_READ_WRITE = 0x30000000
        const val MODE_CREATE = 0x08000000
        const val MODE_TRUNCATE = 0x04000000
        @JvmStatic fun open(file: java.io.File, mode: Int): ParcelFileDescriptor {
            val flags = when (mode and MODE_READ_WRITE) {
                MODE_READ_ONLY -> platform.posix.O_RDONLY
                MODE_WRITE_ONLY -> platform.posix.O_WRONLY
                else -> platform.posix.O_RDWR
            } or (if (mode and MODE_CREATE != 0) platform.posix.O_CREAT else 0) or (if (mode and MODE_TRUNCATE != 0) platform.posix.O_TRUNC else 0)
            val fd = platform.posix.open(file.path, flags, 0x1a4)
            if (fd < 0) throw java.io.FileNotFoundException(file.path)
            return ParcelFileDescriptor(java.io.FileDescriptor(fd), file.length())
        }
    }
}

object BatteryManager {
    const val EXTRA_TEMPERATURE = "temperature"
    const val EXTRA_LEVEL = "level"
}
