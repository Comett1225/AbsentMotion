package app.absentmotion.pc

import app.absentmotion.ui.home.UpdateAnswer
import app.absentmotion.ui.home.UpdateSource
import app.absentmotion.ui.home.Updates
import app.absentmotion.ui.home.answerFor
import app.absentmotion.ui.home.installerName
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.Executors

class UpdateFallbackTest {
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply { executor = Executors.newCachedThreadPool(); start() }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val sha = "b".repeat(64)
    private val names = listOf("AbsentMotion-9.0.0-macos-arm64.dmg", "AbsentMotion-9.0.0-macos-x64.dmg", "AbsentMotion-9.0.0-windows-x64-setup.exe", "AbsentMotion-9.0.0-linux-x86_64.deb")
    private val saved = listOf("am.updateFeed", "am.updateKey").associateWith(System::getProperty)
    private val asked = mutableListOf<String>()

    private val source = object : UpdateSource {
        override val releases = "$base/api"
        override val latest = "$base/releases/latest"
        override val https = false
        override fun asset(tag: String, name: String) = "$base/releases/download/$tag/$name"
        override fun allows(url: URI, first: Boolean) = url.toString().startsWith(base)
    }

    init {
        System.setProperty("am.updateFeed", base)
        System.setProperty("am.updateKey", Base64.getEncoder().encodeToString(pair.public.encoded))
    }

    @After fun stop() {
        server.stop(0)
        for ((key, value) in saved) if (value == null) System.clearProperty(key) else System.setProperty(key, value)
    }

    private fun serve(path: String, status: Int = 200, body: ByteArray = ByteArray(0), location: String? = null, delayMs: Long = 0) = server.createContext(path) { exchange ->
        synchronized(asked) { asked += exchange.requestURI.path }
        if (delayMs > 0) Thread.sleep(delayMs)
        location?.let { exchange.responseHeaders.add("Location", it) }
        runCatching {
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.write(body)
        }
        exchange.close()
    }

    private fun manifest(signed: Boolean = true) {
        val raw = """{"schema": 1, "version": "9.0.0", "minUpdater": 1, "files": [${names.joinToString { """{"name": "$it", "size": 5000, "sha256": "$sha"}""" }}]}""".toByteArray()
        val signature = Signature.getInstance("Ed25519").run {
            initSign(pair.private)
            update("AbsentMotion update v1\n".toByteArray())
            update(raw)
            sign()
        }
        serve("/releases/latest/download/update-manifest.json", 302, location = "/files/list")
        serve("/files/list", body = raw)
        serve("/releases/latest/download/update-manifest.json.sig", body = if (signed) signature else ByteArray(64))
    }

    private fun check() = Updates.fetchLatest(source, quiet = false, cache = File("build/update-fallback-${System.nanoTime()}"))

    @Test fun aRefusedReleaseListFallsBackToTheSignedListWithTheSameChecks() {
        serve("/api", 403)
        manifest()
        val release = check()!!
        assertEquals("9.0.0", release.version)
        assertEquals("$base/releases/tag/v9.0.0", release.link)
        val expected = installerName(names, "9.0.0")
        assertEquals(expected, release.apk?.name)
        org.junit.Assume.assumeTrue(expected != null)
        val apk = release.apk!!
        assertEquals(installerName(names, "9.0.0"), apk.name)
        assertEquals("$base/releases/download/v9.0.0/${apk.name}", apk.url)
        assertEquals(sha, apk.sha256)
        assertEquals("$base/releases/download/v9.0.0/update-manifest.json", apk.manifest)
        assertEquals(5000L, apk.size)
    }

    @Test fun aListWithAWrongSignatureOnlyGivesTheVersionNumberAndThePage() {
        serve("/api", 403)
        manifest(signed = false)
        serve("/releases/latest", 302, location = "/releases/tag/v9.0.0")
        val release = check()!!
        assertEquals("9.0.0", release.version)
        assertNull(release.apk)
    }

    @Test fun anApiThatDoesNotAnswerStillFindsTheVersion() {
        serve("/api", delayMs = 7_000)
        serve("/releases/latest", 302, location = "$base/releases/tag/v9.0.0")
        val release = check()!!
        assertEquals("9.0.0", release.version)
        assertEquals("$base/releases/tag/v9.0.0", release.link)
    }

    @Test fun aRedirectThatLeavesTheReleasesIsNotBelieved() {
        serve("/api", 403)
        serve("/releases/latest", 302, location = "http://example.com/releases/tag/v99.0.0")
        assertNull(check())
    }

    @Test fun whenBothFailTheAnswerIsStillThatItCouldNotCheck() {
        serve("/api", 403)
        serve("/releases/latest", 500)
        assertEquals(UpdateAnswer.Failed, answerFor(check(), "6.1.0"))
        server.stop(0)
        assertEquals(UpdateAnswer.Failed, answerFor(runCatching { check() }.getOrNull(), "6.1.0"))
    }
}
