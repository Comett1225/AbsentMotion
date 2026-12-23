package app.absentmotion

import app.absentmotion.library.WebDav
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavTest {
    private class Received(val path: String, val auth: String?, val body: ByteArray)

    private fun serve(status: String, received: AtomicReference<Received?>, body: () -> Unit = {}): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
                val request = input.readLine().orEmpty()
                val path = request.split(' ').getOrNull(1).orEmpty()
                var auth: String? = null
                var length = 0
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Authorization:", ignoreCase = true)) auth = line.substringAfter(':').trim()
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                val bytes = ByteArray(length)
                var read = 0
                while (read < length) {
                    val now = input.read()
                    if (now < 0) break
                    bytes[read++] = now.toByte()
                }
                received.set(Received(path, auth, bytes.copyOf(read)))
                socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                socket.getOutputStream().flush()
            }
            body()
        }
        return server
    }

    @Test fun uploadsWithBasicAuthAndTheFileName() {
        val received = AtomicReference<Received?>(null)
        val server = serve("201 Created", received) {}
        try {
            val file = File.createTempFile("webdav-", ".zip")
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            val url = WebDav.upload("http://127.0.0.1:${server.localPort}/dav/files/me/AbsentMotion", "me", "secret", file, "backup.zip")
            assertTrue(url.endsWith("/backup.zip"))
            val got = received.get()!!
            assertEquals("/dav/files/me/AbsentMotion/backup.zip", got.path)
            val expected = "Basic " + Base64.getEncoder().encodeToString("me:secret".toByteArray())
            assertEquals(expected, got.auth)
            assertTrue(file.readBytes().contentEquals(got.body))
            file.delete()
        } finally {
            server.close()
        }
    }

    @Test fun aServerErrorIsAnException() {
        val received = AtomicReference<Received?>(null)
        val server = serve("500 Server Error", received) {}
        try {
            val file = File.createTempFile("webdav-", ".zip")
            file.writeBytes(byteArrayOf(9))
            var failed = false
            try {
                WebDav.upload("http://127.0.0.1:${server.localPort}/dav", "", "", file, "backup.zip")
            } catch (e: IOException) {
                failed = true
                assertTrue(e.message.orEmpty().contains("500"))
            }
            assertTrue(failed)
            file.delete()
        } finally {
            server.close()
        }
    }
}
