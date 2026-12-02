package app.absentmotion.pc

import app.absentmotion.desk.DeskOs
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class DeskOpenGlTest {
    private val out = File("build/opengl").also { it.mkdirs() }

    private fun child(name: String, env: Map<String, String>): Pair<String, Map<String, IntArray>> {
        val file = out.resolve("$name.bin").absoluteFile.also { it.delete() }
        val command = listOf(File(System.getProperty("java.home"), "bin/java").path, "-Djava.awt.headless=true",
            "-Dam.native=" + System.getProperty("am.native"), "-Dam.data=" + out.resolve("data-$name").absolutePath,
            "-cp", System.getProperty("java.class.path"), OpenGlChild::class.java.name,
            System.getProperty("am.assets"), System.getProperty("am.repo"), file.path)
        val process = ProcessBuilder(command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(text, 0, process.waitFor())
        val gpu = text.lines().first { it.startsWith("GPU ") }.removePrefix("GPU ")
        val frames = linkedMapOf<String, IntArray>()
        DataInputStream(file.inputStream().buffered()).use { input ->
            repeat(input.readInt()) { frames[input.readUTF()] = IntArray(input.readInt()) { input.readInt() } }
        }
        return gpu to frames
    }

    @Test fun withoutVulkanTheEngineDrawsOnTheGraphicsCardThroughOpenGlAndTheFramesMatchVulkan() {
        assumeTrue(!DeskOs.mac)
        val (glGpu, gl) = child("opengl", mapOf("AM_SKIP_VULKAN" to "1"))
        println("[opengl] $glGpu")
        assumeTrue("no graphics driver here", glGpu.startsWith("1 "))
        assertTrue(glGpu, "OpenGL" in glGpu)
        val (vkGpu, vulkan) = child("vulkan", emptyMap())
        println("[opengl] reference $vkGpu")
        assertEquals(vulkan.keys, gl.keys)
        val off = vulkan.keys.mapNotNull { key ->
            val a = vulkan.getValue(key)
            val b = gl.getValue(key)
            val far = a.indices.count { i -> (0..24 step 8).any { s -> kotlin.math.abs((a[i] ushr s and 255) - (b[i] ushr s and 255)) > 16 } }
            (key to far).takeIf { far * 200 > a.size }
        }
        println("[opengl] ${vulkan.size} frames, ${off.size} differ: $off")
        assertTrue("scenes that differ from Vulkan: $off", off.none { it.first.contains('@') })
        assertTrue("effects that differ from Vulkan: $off", off.size * 20 <= vulkan.size)
    }
}

object OpenGlChild {
    @JvmStatic fun main(args: Array<String>) {
        val repo = File(args[1])
        val frames = linkedMapOf<String, IntArray>()
        DesktopEngine(File(args[0]), repo).use { engine ->
            println("GPU ${DesktopNative.gpuState()} ${DesktopNative.gpuName()}")
            listOf("text", "shapes", "styles", "media", "easing", "audit").forEach { name ->
                val source = repo.resolve("testdata/scenes/$name.xml")
                val scene = Scene.parse(source.readText())
                engine.setScene(scene, source.parentFile)
                val scale = minOf(1.0, 640.0 / maxOf(scene.width, scene.height))
                val width = (scene.width * scale).toInt().coerceAtLeast(1)
                val height = (scene.height * scale).toInt().coerceAtLeast(1)
                listOf(500, 1500).forEach { ms -> frames["$name@$ms"] = engine.render(ms, width, height).getRGB(0, 0, width, height, null, 0, width) }
            }
            val sample = "testdata/media/test-image.jpg"
            engine.definitions.forEach { def ->
                val text = def.category == "text"
                val body = if (text) XmlNode("text", mapOf("id" to "1", "startTime" to "0", "endTime" to "2999", "size" to "30", "font" to "googlefonts?name=Roboto&weight=700",
                    "wrapWidth" to "400", "align" to "center", "fillType" to "color"), listOf(XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to "256,192,0")))),
                    XmlNode("fillColor", mapOf("value" to "#ffffffff")), XmlNode("content", text = "Absent Motion"), def.instance()))
                else XmlNode("shape", mapOf("id" to "1", "startTime" to "0", "endTime" to "2999", "s" to ".rect", "fillType" to "media", "fillImage" to sample, "mediaFillMode" to "fill"),
                    listOf(XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to "256,192,0")))), XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to "450,320")), def.instance()))
                engine.setScene(Scene(XmlNode("scene", mapOf("width" to "512", "height" to "384", "fps" to "30", "totalTime" to "2999", "bgcolor" to "#ff14161a"),
                    listOf(XmlNode("media", mapOf("uri" to sample, "type" to "image/jpeg")), body))), repo)
                runCatching { engine.render(500, 256, 192).getRGB(0, 0, 256, 192, null, 0, 256) }.getOrNull()?.let { frames["effect ${def.key}"] = it }
            }
        }
        DataOutputStream(File(args[2]).outputStream().buffered()).use { output ->
            output.writeInt(frames.size)
            frames.forEach { (key, pixels) -> output.writeUTF(key); output.writeInt(pixels.size); pixels.forEach(output::writeInt) }
        }
        System.out.flush()
        Runtime.getRuntime().halt(0)
    }
}
