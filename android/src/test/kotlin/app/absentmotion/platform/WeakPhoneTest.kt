package app.absentmotion.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeakPhoneTest {
    @Test fun lowMemoryOrASlowGpuMakesAPhoneWeak() {
        assertTrue(weakPhone(3700, 512, ""))
        assertTrue(weakPhone(7600, 384, ""))
        assertTrue(weakPhone(7600, 512, "Mali-G57 (Vulkan 1.1.0, driver 1.0.0, graphite)"))
        assertTrue(weakPhone(7600, 512, "Adreno (TM) 610 (Vulkan 1.1.0, driver 1.0.0, graphite)"))
        assertTrue(weakPhone(7600, 512, "PowerVR Rogue GE8320 (OpenGL ES 3.2)"))
        assertFalse(weakPhone(7600, 512, "Mali-G710 (Vulkan 1.3.0, driver 1.0.0, graphite)"))
        assertFalse(weakPhone(7600, 512, "Adreno (TM) 740 (Vulkan 1.3.0, driver 1.0.0, graphite)"))
        assertFalse(weakPhone(0, 512, ""))
    }
}
