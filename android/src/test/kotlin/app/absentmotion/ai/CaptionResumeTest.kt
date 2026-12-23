package app.absentmotion.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class CaptionResumeTest {
    @Test fun captionModelsDownloadThroughTheResumingFetch() {
        for (precise in listOf(false, true)) {
            val file = CaptionModel.modelFile(precise)
            assertTrue(file.url.endsWith("/" + CaptionModel.name(precise)))
            assertTrue(file.url.startsWith("https://"))
            assertEquals(CaptionModel.bytes(precise), file.bytes)
        }
        val data = ByteArray(200_000) { (it * 7).toByte() }
        val sha = CaptionModel.sha256(data.inputStream())
        val dir = java.nio.file.Files.createTempDirectory("caption-resume").toFile()
        val open = modelConnection
        var asked: String? = null
        modelConnection = { url ->
            object : HttpURLConnection(URL(url)) {
                override fun connect() {}
                override fun usingProxy() = false
                override fun disconnect() {}
                override fun getResponseCode() = if (asked != null) HTTP_PARTIAL else HTTP_OK
                override fun setRequestProperty(key: String, value: String) { if (key == "Range") asked = value }
                override fun getInputStream() = data.copyOfRange(asked?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0, data.size).inputStream()
            }
        }
        try {
            val target = File(dir, "model.bin")
            File(target.path + ".part").writeBytes(data.copyOfRange(0, 80_000))
            runBlocking { fetch(ModelFile("model.bin", "https://example.invalid/model.bin", data.size.toLong(), sha), target, {}, {}) }
            assertEquals("bytes=80000-", asked)
            assertArrayEquals(data, target.readBytes())
            assertFalse(File(target.path + ".part").exists())
        } finally {
            modelConnection = open
            dir.deleteRecursively()
        }
    }
}
