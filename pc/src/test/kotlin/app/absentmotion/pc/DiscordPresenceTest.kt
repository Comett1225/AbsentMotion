package app.absentmotion.pc

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class DiscordPresenceTest {
    private val id = "12345678901234567"

    private fun fakeServer(folder: java.nio.file.Path, got: LinkedBlockingQueue<Pair<Int, String>>): ServerSocketChannel {
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(folder.resolve("discord-ipc-0")))
        Thread {
            runCatching {
                val c = server.accept()
                val input = Channels.newInputStream(c)
                val output = Channels.newOutputStream(c)
                got.add(DiscordClient.read(input))
                DiscordClient.frame(output, 1, "{\"cmd\":\"DISPATCH\",\"evt\":\"READY\"}")
                while (true) got.add(DiscordClient.read(input))
            }
        }.apply { isDaemon = true }.start()
        return server
    }

    @Test
    fun handshakeActivityAndClear() {
        val dir = Files.createTempDirectory("dc")
        val got = LinkedBlockingQueue<Pair<Int, String>>()
        val server = fakeServer(dir, got)
        val client = DiscordClient(id, "Editing a video", { DiscordClient.unixLink(listOf(dir.toString())) }, 100)
        client.start()
        val hello = got.poll(5, TimeUnit.SECONDS)!!
        assertEquals(0, hello.first)
        assertTrue(hello.second.contains("\"client_id\":\"$id\""))
        val set = got.poll(5, TimeUnit.SECONDS)!!.second
        assertTrue(set.contains("SET_ACTIVITY") && set.contains("\"large_image\":\"logo\"") && set.contains("\"details\":\"Editing a video\""))
        client.stop()
        val clear = got.poll(5, TimeUnit.SECONDS)!!.second
        assertTrue(clear.contains("\"activity\":null"))
        server.close()
    }

    @Test
    fun stopReturnsWhileDiscordHangs() {
        val ready = ByteArrayOutputStream().also { DiscordClient.frame(it, 1, "{\"evt\":\"READY\"}") }.toByteArray()
        val shown = CountDownLatch(1)
        val hang = CountDownLatch(1)
        var writes = 0
        val input = SequenceInputStream(ByteArrayInputStream(ready), object : InputStream() { override fun read(): Int { hang.await(); return -1 } })
        val output = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) { if (++writes == 2) shown.countDown(); if (writes > 2) hang.await() }
        }
        val client = DiscordClient(id, "Editing a video", { DiscordLink(input, output) {} }, 100)
        client.start()
        assertTrue(shown.await(5, TimeUnit.SECONDS))
        val stopper = Thread { client.stop() }.apply { isDaemon = true; start() }
        stopper.join(1000)
        val stuck = stopper.isAlive
        hang.countDown()
        assertFalse(stuck)
    }

    @Test
    fun invalidIdDoesNothing() {
        var tries = 0
        val client = DiscordClient("invalid", "Editing a video", { tries++; null }, 10)
        client.start()
        Thread.sleep(100)
        assertTrue(!client.active)
        assertEquals(0, tries)
        client.stop()
    }

    @Test
    fun discordAbsentIsQuiet() {
        val dir = Files.createTempDirectory("dc")
        assertNull(DiscordClient.unixLink(listOf(dir.toString())))
        var tries = 0
        val client = DiscordClient(id, "Editing a video", { tries++; null }, 20)
        client.start()
        Thread.sleep(150)
        client.stop()
        assertTrue(tries > 1)
    }

    @Test
    fun frameRoundTrip() {
        val out = ByteArrayOutputStream()
        DiscordClient.frame(out, 1, "{\"a\":1}")
        assertEquals(1 to "{\"a\":1}", DiscordClient.read(ByteArrayInputStream(out.toByteArray())))
        assertNotNull(DiscordClient.socketFolders(mapOf("XDG_RUNTIME_DIR" to "/run/user/1")).find { it.endsWith("snap.discord") })
    }
}
