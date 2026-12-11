package java.nio.file.attribute

import java.util.concurrent.TimeUnit

class FileTime private constructor(private val millis: Long) : Comparable<FileTime> {
    fun toMillis(): Long = millis
    fun to(unit: TimeUnit): Long = unit.convert(millis, TimeUnit.MILLISECONDS)
    override fun compareTo(other: FileTime): Int = millis.compareTo(other.millis)
    override fun equals(other: Any?): Boolean = other is FileTime && other.millis == millis
    override fun hashCode(): Int = millis.hashCode()

    companion object {
        fun fromMillis(millis: Long): FileTime = FileTime(millis)
    }
}
