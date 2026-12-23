package app.absentmotion.pc

import app.absentmotion.ai.AiNative
import app.absentmotion.ai.Whisper
import app.absentmotion.desk.DeskOs
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO

class DeskArabicFoldersTest {
    private val dir = File("build/arabic-folders/مستخدم/AppData").absoluteFile

    @Before fun windowsOnly() {
        assumeTrue("folders with Arabic letters are checked on Windows", DeskOs.windows)
        dir.deleteRecursively()
        dir.mkdirs()
    }

    private fun scene(font: File) = """<scene width="300" height="120" fps="30" totalTime="1000" bgcolor="#ff000000"><text id="1" startTime="0" endTime="1000" fillType="color" size="30" """ +
        """font="imported?name=x.ttf" wrapWidth="280" align="center" _fontPath="${font.path}" _fontFamily="x" _fontIndex="0">""" +
        """<transform><location value="150,60,0"/></transform><fillColor value="#ffffffff"/><content>Abc Xyz</content></text></scene>"""

    private fun drawn(xml: String): Int {
        val handle = DesktopNative.create()
        try {
            assertEquals(null, DesktopNative.setScene(handle, xml))
            return DesktopNative.still(handle, 0.0, 300, 120, true)!!.contentHashCode()
        } finally {
            DesktopNative.destroy(handle)
        }
    }

    @Test fun aPictureLoadsFromAFolderWithArabicLetters() {
        val file = dir.resolve("صور/صورة.png").also { it.parentFile.mkdirs() }
        ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", file)
        val handle = DesktopNative.create()
        try {
            assertTrue(DesktopNative.setPicture(handle, file.toURI().toString(), file.path, false))
        } finally {
            DesktopNative.destroy(handle)
        }
    }

    @Test fun aFontLoadsFromAFolderWithArabicLetters() {
        val source = File("../shared/assets/fonts/Anton/Anton-Regular.ttf")
        val plain = source.copyTo(File("build/arabic-folders/plain/font.ttf").absoluteFile, overwrite = true)
        val arabic = source.copyTo(dir.resolve("خطوط/خط.ttf"))
        assertEquals(drawn(scene(plain)), drawn(scene(arabic)))
        assertNotEquals(drawn(scene(dir.resolve("خطوط/غير موجود.ttf"))), drawn(scene(arabic)))
    }

    @Test fun anAiModelLoadsFromAFolderWithArabicLetters() {
        assumeTrue(AiNative.loaded)
        val folder = dir.resolve("نماذج").also { it.mkdirs() }
        val param = folder.resolve("نموذج.param").apply { writeText("7767517\n2 2\nInput data 0 1 data\nConvolution conv 1 1 data out 0=1 1=1 5=1 6=1\n") }
        val bin = folder.resolve("نموذج.bin").apply { writeBytes(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putFloat(1f).putFloat(0f).array()) }
        val handle = AiNative.nativeOpen(param.path, bin.path, null, 1f, false)
        assertNotEquals(0L, handle)
        AiNative.nativeClose(handle)
    }

    @Test fun aSpeechModelLoadsFromAFolderWithArabicLetters() {
        val source = File("../third_party/whisper.cpp/models/for-tests-ggml-base.bin")
        assumeTrue("whisper.cpp test model", source.isFile)
        val model = source.copyTo(dir.resolve("نماذج/ggml-base.bin"))
        fun method(name: String, vararg types: Class<*>) = Whisper::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }
        val handle = method("nativeOpen", String::class.java, Int::class.javaPrimitiveType!!).invoke(Whisper, model.path, 0) as Long
        assertNotEquals(0L, handle)
        method("nativeClose", Long::class.javaPrimitiveType!!).invoke(Whisper, handle)
    }
}
