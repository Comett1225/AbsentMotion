package app.absentmotion.pc

import app.absentmotion.brushes.BrushProblem
import app.absentmotion.brushes.importBrushes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

class DeskBrushImportTest {
    private fun png(w: Int, h: Int, argb: (Int, Int) -> Int) = ByteArrayOutputStream().also { out ->
        ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { img -> for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, argb(x, y)) }, "png", out)
    }.toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, data) in entries) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() } }
    }.toByteArray()

    private fun tipAlpha(png: ByteArray, x: Int, y: Int) = ImageIO.read(png.inputStream()).getRGB(x, y) ushr 24

    private val shape = png(64, 64) { x, y -> if (Math.hypot(x - 31.5, y - 31.5) < 20) -1 else 0xFF000000.toInt() }
    private val grain = png(32, 32) { x, y -> if ((x / 4 + y / 4) % 2 == 0) -1 else 0xFF202020.toInt() }

    @Test fun procreateBrushesBringTheirShapeAndGrain() {
        val one = importBrushes("Inky.brush", zip("Brush.archive" to ByteArray(0), "Shape.png" to shape, "Grain.png" to grain)).brushes.single()
        assertEquals("Inky", one.name)
        assertEquals("Procreate", one.format)
        val tip = assertNotNullBytes(one.tip)
        assertTrue("white on black: the white disc paints", tipAlpha(tip, 20, 20) > 200)
        assertTrue("and the black around it does not", tipAlpha(tip, 0, 0) < 30)
        assertNotNull(one.texture)
        assertEquals(1f, one.grain)
        val set = importBrushes("Set.brushset", zip("brushset.plist" to ByteArray(0), "A1/Brush.archive" to ByteArray(0), "A1/Shape.png" to shape,
            "B2/Brush.archive" to ByteArray(0), "B2/Shape.png" to shape, "B2/Grain.png" to png(8, 8) { _, _ -> -1 }))
        assertEquals(listOf("Set 1", "Set 2"), set.brushes.map { it.name })
        assertNull("a plain white grain is no grain", set.brushes[1].texture)
        val noShape = importBrushes("Empty.brush", zip("Brush.archive" to ByteArray(0)))
        assertNull("no shape: the round tip", noShape.brushes.single().tip)
    }

    private fun assertNotNullBytes(bytes: ByteArray?): ByteArray { assertNotNull(bytes); return bytes!! }

    @Test fun picturesBecomeTipsWhicheverWayRoundTheyAre() {
        val inkOnPaper = importBrushes("splat.png", png(40, 40) { x, y -> if (Math.hypot(x - 19.5, y - 19.5) < 12) 0xFF000000.toInt() else -1 }).brushes.single()
        val tip = assertNotNullBytes(inkOnPaper.tip)
        val img = ImageIO.read(tip.inputStream())
        assertTrue("black ink on white paper: the ink paints", (img.getRGB(img.width / 2, img.height / 2) ushr 24) > 200 && (img.getRGB(0, 0) ushr 24) < 60)
        val cutOut = importBrushes("leaf.png", png(40, 40) { x, y -> if (x in 10..30 && y in 5..35) 0xFF336633.toInt() else 0 }).brushes.single()
        val leaf = ImageIO.read(assertNotNullBytes(cutOut.tip).inputStream())
        assertEquals("transparent pictures use their own outline, cropped", 21 to 31, leaf.width to leaf.height)
        assertEquals(BrushProblem.NoTip, importBrushes("blank.png", png(10, 10) { _, _ -> -1 }).failures.single().second)
        assertEquals(BrushProblem.NotBrush, importBrushes("notes.txt", "not a picture".toByteArray()).failures.single().second)
    }
}
