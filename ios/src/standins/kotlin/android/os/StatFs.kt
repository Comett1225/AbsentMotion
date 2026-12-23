package android.os

class StatFs(path: String) {
    private val file = java.io.File(path)
    val availableBytes: Long get() = file.usableSpace
    val freeBytes: Long get() = file.freeSpace
    val totalBytes: Long get() = file.totalSpace
    val blockSizeLong: Long get() = 4096
    val availableBlocksLong: Long get() = availableBytes / 4096
}
