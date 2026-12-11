package java.nio.file.attribute

interface BasicFileAttributes {
    fun lastModifiedTime(): FileTime
    fun lastAccessTime(): FileTime
    fun creationTime(): FileTime
    fun isRegularFile(): Boolean
    fun isDirectory(): Boolean
    fun size(): Long
    fun fileKey(): Any?
}
