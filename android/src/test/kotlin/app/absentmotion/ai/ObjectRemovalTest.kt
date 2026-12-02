package app.absentmotion.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObjectRemovalTest {
    @Test fun selectionGrowsFeathersAndFillsOnlyWhatTheCameraNeverShowed() = runBlocking {
        val mask = ByteArray(100 * 100)
        paintStrokes(mask, 100, 100, listOf(Stroke(listOf(0.5f to 0.5f), 0.1f)))
        val alpha = growAndFeather(mask, 100, 100, 3, 4)
        assertEquals(255, alpha[50 * 100 + 50].toInt() and 0xFF)
        assertEquals(255, alpha[50 * 100 + 57].toInt() and 0xFF)
        assertTrue((alpha[50 * 100 + 60].toInt() and 0xFF) in 1..254)
        assertEquals(0, alpha[50 * 100 + 70].toInt())
        assertEquals(listOf(42, 42, 58, 58), holeBounds(alpha, 100, 100)!!.toList())

        val light = inpaintWindow(intArrayOf(400, 300, 440, 360), 1920, 1080, light = true, limit = 768)
        assertEquals(listOf(512, 512, 512, 512), listOf(light.width, light.height, light.netWidth, light.netHeight))
        assertTrue(light.x <= 400 && light.x + light.width >= 440 && light.y <= 300 && light.y + light.height >= 360)
        val strong = inpaintWindow(intArrayOf(0, 0, 1500, 1000), 1920, 1080, light = false, limit = 768)
        assertTrue(strong.netWidth % 8 == 0 && strong.netHeight % 8 == 0 && maxOf(strong.netWidth, strong.netHeight) <= 768)

        val sky = 0xFF3366CC.toInt()
        val person = 0xFFFF0000.toInt()
        val plate = CleanPlate(40, 40)
        var fills = 0
        val fill: suspend (IntArray, ByteArray) -> IntArray? = { base, _ -> fills++; IntArray(base.size) { 0xFF00FF00.toInt() } }
        fun frame(left: Int) = IntArray(1600) { if (it % 40 in left until left + 10) person else sky } to ByteArray(1600) { if (it % 40 in left until left + 10) -1 else 0 }
        val (first, firstHole) = frame(0)
        assertEquals(0xFF00FF00.toInt(), plate.background(first, firstHole, fill)[5])
        val (second, secondHole) = frame(20)
        val clean = plate.background(second, secondHole, fill)
        assertEquals(sky, clean[25])
        assertEquals(1, fills)
    }

    @Test fun phonesRemoveOnSmallerPicturesWithoutCopyingTheWindow() {
        val phone = removeSide(8000, 6000, desktop = false)
        assertTrue(phone.toLong() * (phone * 3 / 4) <= PHONE_REMOVE_PIXELS && phone > 3200)
        assertTrue(removeSide(4000, 3000, desktop = false) < 4000)
        assertEquals(4000, removeSide(4000, 3000, desktop = true))
        assertEquals(3000, removeSide(3000, 2000, desktop = false))

        val big = IntArray(30 * 20) { it * 7919 or 0xFF000000.toInt() }
        val crop = IntArray(10 * 8) { big[(5 + it / 10) * 30 + 4 + it % 10] }
        assertArrayEquals(crop, resample(big, 10, 8, 10, 8, 4, 5, 30))
        assertArrayEquals(resample(crop, 10, 8, 5, 4), resample(big, 10, 8, 5, 4, 4, 5, 30))
        assertArrayEquals(resample(crop, 10, 8, 16, 12), resample(big, 10, 8, 16, 12, 4, 5, 30))
    }
}
