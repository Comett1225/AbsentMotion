package app.absentmotion.desk

import android.app.ActivityManager
import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory

object DeskMemory {
    private const val MIB = 1L shl 20

    fun softHeapBytes(physical: Long, heapMax: Long): Long =
        (physical / 8).coerceAtLeast(768 * MIB).coerceAtMost(heapMax)

    fun tune() {
        val heapMax = Runtime.getRuntime().maxMemory()
        val soft = softHeapBytes(ActivityManager.MemoryInfo().totalMem, heapMax)
        if (soft < heapMax) runCatching {
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java).setVMOption("SoftMaxHeapSize", soft.toString())
        }
    }
}
