package app.absentmotion.model

import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.StagedExports
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LargeProjectXmlTest {
    @Test fun thousandsOfSvgLayersUseBoundedMemoryForXmlAndExportStaging() {
        val path = XmlNode("path", mapOf("d" to "M0 0 " + "L1 1 L2 2 ".repeat(2048) + "Z"))
        val layers = List(3000) { index ->
            XmlNode("shape", mapOf("id" to "${index + 1}", "label" to "Vector & 形", "s" to ".path"), listOf(path))
        }
        val scene = Scene.create("Large vectors", 1920, 1080, 30, 0)
        val large = Scene(scene.node.copy(children = layers))
        val settings = ExportSettings(1080, 30)
        val allocations = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean::class.java)
        if (!allocations.isThreadAllocatedMemoryEnabled) allocations.isThreadAllocatedMemoryEnabled = true
        scene.node.xmlBytes()
        StagedExports.key(scene, settings, ExportKind.Video, 0)
        val before = allocations.getThreadAllocatedBytes(Thread.currentThread().id)
        val size = large.node.xmlBytes()
        val key = StagedExports.key(large, settings, ExportKind.Video, 0)
        val allocated = allocations.getThreadAllocatedBytes(Thread.currentThread().id) - before
        assertTrue("only $size serialized bytes", size > 58L * 1024 * 1024)
        assertTrue("allocated $allocated bytes while counting and hashing $size bytes", allocated in 0 until 8L * 1024 * 1024)
        assertEquals(32, key.length)
    }

    @Test fun parsingALargeProjectDoesNotKeepIndentationInTheTree() {
        val layers = List(4000) { index -> XmlNode("shape", mapOf("id" to "$index", "startTime" to "0", "endTime" to "999")) }
        val xml = XmlNode("scene", mapOf("width" to "1920", "height" to "1080", "fps" to "30"), layers).toXml()
        val parsed = XmlNode.parse(xml)
        assertEquals(4000, parsed.children.size)
        assertTrue(parsed.text.isEmpty())
        assertTrue(parsed.children.all { it.text.isEmpty() })
    }

    @Test fun streamingPreservesEscapesAndUnicodeAtTheBufferBoundary() {
        val value = "x".repeat(8191) + "🎨<&>\"\t\n\r" + "y".repeat(8192)
        val node = XmlNode("scene", mapOf("title" to value), listOf(XmlNode("content", text = value)))
        val bytes = ByteArrayOutputStream().also { it.writeUtf8(node::writeXml) }.toByteArray()
        val xml = bytes.toString(Charsets.UTF_8)
        assertEquals(node.toXml(), xml)
        assertEquals(node, XmlNode.parse(xml.reader()))
    }
}
