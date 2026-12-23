package app.absentmotion.ui.home

import app.absentmotion.library.sha256String
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.net.URI

class HttpCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: HttpServer
    private val seenIfNoneMatch = mutableListOf<String?>()
    private var nextStatus = 200
    private var nextEtag: String? = "\"v1\""
    private var nextBody: ByteArray = "v1-payload".toByteArray()

    private inner class Local : UpdateSource {
        override val releases get() = "http://127.0.0.1:${server.address.port}/feed"
        override val https = false
        override fun asset(tag: String, name: String) = releases
        override fun allows(url: URI, first: Boolean) = url.scheme == "http" && url.host == "127.0.0.1" && url.port == server.address.port
    }

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/feed") { exchange ->
            seenIfNoneMatch += exchange.requestHeaders.getFirst("If-None-Match")
            if (nextStatus == 304) {
                exchange.sendResponseHeaders(304, -1)
            } else {
                nextEtag?.let { exchange.responseHeaders.add("ETag", it) }
                exchange.sendResponseHeaders(nextStatus, nextBody.size.toLong())
                exchange.responseBody.use { it.write(nextBody) }
            }
            exchange.close()
        }
        server.start()
    }

    @After fun tearDown() {
        server.stop(0)
    }

    @Test fun failedBodyWriteClearsStaleEtagAndNeverServesCorrupt304() {
        val dir = tmp.newFolder()
        val cache = HttpCache(dir)
        val http = TrustedHttp(Local())
        val url = "http://127.0.0.1:${server.address.port}/feed"

        assertArrayEquals("v1-payload".toByteArray(), cache.get(http, url, 1024))
        assertNull(seenIfNoneMatch.last())

        nextStatus = 304
        assertArrayEquals("v1-payload".toByteArray(), cache.get(http, url, 1024))
        assertEquals("\"v1\"", seenIfNoneMatch.last())

        val key = sha256String(url).take(32)
        File(dir, "$key.body.tmp").mkdirs()
        nextStatus = 200
        nextEtag = "\"v2\""
        nextBody = "v2-payload".toByteArray()
        assertArrayEquals("v2-payload".toByteArray(), cache.get(http, url, 1024))
        assertFalse(File(dir, "$key.etag").exists())
        assertArrayEquals("v1-payload".toByteArray(), File(dir, "$key.body").readBytes())

        File(dir, "$key.body.tmp").delete()
        cache.get(http, url, 1024)
        assertNull(seenIfNoneMatch.last())
        assertArrayEquals("v2-payload".toByteArray(), File(dir, "$key.body").readBytes())
        assertEquals("\"v2\"", File(dir, "$key.etag").readText().trim())
    }

    @Test fun headersSeparateCacheKeysAnd304RespectsMaxBytes() {
        val dir = tmp.newFolder()
        val cache = HttpCache(dir)
        val http = TrustedHttp(Local())
        val url = "http://127.0.0.1:${server.address.port}/feed"

        nextStatus = 200
        nextEtag = "\"j1\""
        nextBody = "json-body".toByteArray()
        assertArrayEquals("json-body".toByteArray(), cache.get(http, url, 1024, mapOf("Accept" to "application/json")))
        assertNull(seenIfNoneMatch.last())

        nextEtag = "\"t1\""
        nextBody = "text-body".toByteArray()
        assertArrayEquals("text-body".toByteArray(), cache.get(http, url, 1024, mapOf("Accept" to "text/plain")))
        assertNull(seenIfNoneMatch.last())

        nextStatus = 304
        assertArrayEquals("json-body".toByteArray(), cache.get(http, url, 1024, mapOf("Accept" to "application/json")))
        assertEquals("\"j1\"", seenIfNoneMatch.last())
        assertNull(cache.get(http, url, 4, mapOf("Accept" to "application/json")))
    }
}
