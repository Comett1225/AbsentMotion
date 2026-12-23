package app.absentmotion.tools.custom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class ToolNetTest {
    @Test fun hostEntries() {
        assertEquals("api.github.com", allowedHost("api.github.com", false))
        assertEquals("a.com:8443", allowedHost("a.com:8443", false))
        for (bad in listOf("localhost", "a.localhost", "printer.local", "x.internal", "127.0.0.1", "10.0.0.1", "github", "GITHUB.com", "gіthub.com", "*.a.com",
            "a.com:0", "a.com:99999", "a..com", "-a.com", "a.123", "0x7f.0.0.1", "[::1]", "a.com:", "a com", "router.home.arpa")) {
            assertNull(bad, allowedHost(bad, false))
        }
        assertEquals("192.168.1.20:8080", allowedHost("192.168.1.20:8080", true))
        assertNull(allowedHost("a.com:443", false))
        assertNull(allowedHost("con.example.com:65536", false))
        assertTrue(safeName("green.cube"))
        for (bad in listOf("CON", "nul.txt", "Com1", "lpt9.cube", "../x", ".hidden", "a/b", "")) assertFalse(bad, safeName(bad))
        assertEquals("nas.local", allowedHost("nas.local", true))
    }

    private fun refused(url: String, hosts: List<String> = listOf("api.github.com", "a.com:8443")) {
        try { targetOf(url, hosts, false); fail(url) } catch (_: ToolStop) {}
    }

    @Test fun addresses() {
        targetOf("https://api.github.com/repos/x/y?a=1", listOf("api.github.com"), false).let { assertEquals("/repos/x/y?a=1", it.path); assertEquals(443, it.port) }
        targetOf("https://API.GitHub.com:443/", listOf("api.github.com"), false)
        targetOf("https://a.com:8443/x", listOf("a.com:8443"), false)
        for (url in listOf("http://api.github.com/", "ftp://api.github.com/", "https://evil.com/", "https://api.github.com.evil.com/", "https://api.github.com@evil.com/",
            "https://evil.com#@api.github.com/", "https://api.github.com:8080/", "https://a.com/", "https://api.github.com./", "https://api.github.com\\@evil.com/",
            "https:///api.github.com/", "//api.github.com/", "https://api.github.com/\r\nHost: evil.com", "javascript:alert(1)", "https://xn--gthub-cta.com/")) refused(url)
    }

    @Test fun onlyPublicAddresses() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.0.10", "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1", "255.255.255.255",
            "::1", "fe80::1", "fc00::1", "::ffff:127.0.0.1", "::ffff:192.168.1.1", "64:ff9b::a00:1", "64:ff9b:1::808:808", "2002:c0a8:0101::1", "2001:db8::1", "2001::1")) {
            assertFalse(ip, publicAddress(InetAddress.getByName(ip)))
        }
        for (ip in listOf("140.82.112.6", "1.1.1.1", "2606:4700:4700::1111")) assertTrue(ip, publicAddress(InetAddress.getByName(ip)))
    }

    private class Server(val answers: List<String>) : AutoCloseable {
        val socket = ServerSocket(0)
        val hits = ArrayList<String>()
        init {
            thread(isDaemon = true) {
                for (answer in answers) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    s.use {
                        val request = it.getInputStream().bufferedReader().readLine().orEmpty()
                        synchronized(hits) { hits += request }
                        it.getOutputStream().write(answer.toByteArray(Charsets.ISO_8859_1))
                    }
                }
            }
        }
        override fun close() = socket.close()
    }

    private fun http(server: Server, hosts: List<String> = listOf("files.example.com", "cdn.example.com"), resolve: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.216.34")) }) =
        ToolHttp(hosts, false, resolve, open = { _, _ -> Socket("127.0.0.1", server.socket.localPort) })

    @Test fun followsRedirectsOnlyToListedHosts() {
        Server(listOf("HTTP/1.1 302 Found\r\nLocation: https://cdn.example.com/b\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")).use { s ->
            assertEquals("hello", http(s).text("https://files.example.com/a", 100))
            assertEquals(listOf("GET /a HTTP/1.1", "GET /b HTTP/1.1"), s.hits)
        }
        for (location in listOf("https://evil.example.org/x", "http://cdn.example.com/x", "https://127.0.0.1/x", "https://cdn.example.com:444/x", "file:///etc/hosts")) {
            Server(listOf("HTTP/1.1 301 Moved\r\nLocation: $location\r\n\r\n", "HTTP/1.1 200 OK\r\n\r\nsecret")).use { s ->
                try { http(s).text("https://files.example.com/a", 100); fail(location) } catch (_: ToolStop) {}
                assertEquals(1, s.hits.size)
            }
        }
        Server(List(7) { "HTTP/1.1 302 Found\r\nLocation: /again\r\n\r\n" }).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (e: ToolStop) { assertTrue(e.message!!.contains("redirect")) }
        }
    }

    @Test fun namesThatPointInsideAreRefused() {
        for (inside in listOf(listOf("10.0.0.5"), listOf("93.184.216.34", "127.0.0.1"), listOf("::1"))) {
            Server(listOf("HTTP/1.1 200 OK\r\n\r\nx")).use { s ->
                try { http(s, resolve = { inside.map(InetAddress::getByName) }).text("https://files.example.com/a", 100); fail(inside.toString()) } catch (_: ToolStop) {}
                assertTrue(s.hits.isEmpty())
            }
        }
    }

    @Test fun sizesAreCapped() {
        Server(listOf("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n" + "x".repeat(1000))).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (e: ToolStop) { assertTrue(e.message!!.contains("larger")) }
        }
        Server(listOf("HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(1000))).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (e: ToolStop) { assertTrue(e.message!!.contains("larger")) }
        }
        Server(listOf("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n")).use { s ->
            assertEquals("hello world", http(s).text("https://files.example.com/a", 100))
        }
        Server(listOf("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFF\r\n" + "x".repeat(500))).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (_: ToolStop) {}
        }
        Server(listOf("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\nxx")).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (_: ToolStop) {}
        }
        Server(listOf("HTTP/1.1 200 OK\r\n" + "X-A: ${"y".repeat(8000)}\r\n".repeat(10) + "\r\n")).use { s ->
            try { http(s).text("https://files.example.com/a", 100); fail() } catch (_: ToolStop) {}
        }
    }
}
