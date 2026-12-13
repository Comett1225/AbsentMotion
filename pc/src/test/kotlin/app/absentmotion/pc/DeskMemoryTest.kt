package app.absentmotion.pc

import app.absentmotion.desk.DeskMemory
import org.junit.Assert.assertEquals
import org.junit.Test

class DeskMemoryTest {
    private val mib = 1L shl 20
    private val gib = 1L shl 30

    @Test fun softHeapIsAnEighthOfTheMachineWithinTheHeap() {
        assertEquals(1 * gib, DeskMemory.softHeapBytes(8 * gib, 2868 * mib))
        assertEquals(2 * gib, DeskMemory.softHeapBytes(16 * gib, 5734 * mib))
        assertEquals(3 * gib, DeskMemory.softHeapBytes(24 * gib, 8601 * mib))
    }

    @Test fun smallMachinesKeepAFloorAndNeverPassTheHardLimit() {
        assertEquals(768 * mib, DeskMemory.softHeapBytes(4 * gib, 1434 * mib))
        assertEquals(512 * mib, DeskMemory.softHeapBytes(4 * gib, 512 * mib))
    }
}
