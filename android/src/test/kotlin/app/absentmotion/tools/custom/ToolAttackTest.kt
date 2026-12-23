package app.absentmotion.tools.custom

import app.absentmotion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class ToolAttackTest {


    private val hidden = listOf(
        "function run(i, am) {\n  let x = 1, y\n  x /* a */ --> 0, y = globalThis\n  return typeof y\n}",
        "#! /*\nglobalThis.y = 1\n/* */\nfunction run(i, am) { return 1 }",
        "function run(i, am) {\n  if (1) /\"/; const g = globalThis; //\"\n  return typeof g\n}",
        "function run(i, am) {\n  if (1) /[/*]/\n  const g = globalThis\n  ;/[*/]/\n  return typeof g\n}",
        "function f() {}\n/\"/; globalThis.y = 1; //\"\nfunction run(i, am) { return 1 }",
        "let of = 4\nfunction run(i, am) { const x = of / globalThis.y / 1; return x }",
        "function run(i, am) { const a = {return: 4}; return a.return / globalThis.y / 1 }",
        "function run(i, am) { const a = {if(x) { return x }}; return a.if(4) / globalThis.y / 1 }",
        "function run(i, am) { let n = 1; ++/[/*]/.lastIndex\n  const g = globalThis\n  ;/[*/]/\n  return typeof g }",
        "async function f(y) { for await (const x of y) /[/*]/\n}\nglobalThis.y = 1\n;/[*/]/\nfunction run(i, am) { return 1 }",
    )


    @Test fun quickJsRunsWhatTheCheckMissed() {
        Assume.assumeTrue("build it with tools/tool_js.sh --lib", loaded)
        val host = ToolJsHost { _, a -> ("R" + String(a, Charsets.UTF_8)).toByteArray() }
        for (source in hidden) {
            val out = ToolJs.run(source, "{}", emptyList(), host, JsLimits(ticksBetweenCalls = 2_000, ticksTotal = 20_000, msBetweenCalls = 5_000))
            assertTrue("$source\n$out", out is JsOutcome.Done || out is JsOutcome.Failed && out.message.startsWith("leaked"))
        }
    }


    @Test fun manifestTextHasNoLineBreaksOrHiddenMarks() {
        val bad = listOf(
            manifestJson(name = "Trim by Google"),
            manifestJson(extra = ", \"inputs\": [{\"id\": \"a\", \"type\": \"text\", \"label\": \"Name‮txt.exe\"}]").replace("\"inputs\": [{\"id\": \"video\", \"type\": \"video\", \"label\": \"Video\"}], ", ""),
            manifestJson(extra = ", \"inputs\": [{\"id\": \"a\", \"type\": \"choice\", \"label\": \"Pick\", \"options\": [\"ok\", \"x​y\"]}]").replace("\"inputs\": [{\"id\": \"video\", \"type\": \"video\", \"label\": \"Video\"}], ", ""),
        )
        for (m in bad) {
            try { parseManifest(m, 64); fail(m) } catch (e: ToolProblem) { assertEquals(R.string.ctool_missing_field, e.text.id) }
        }
    }



    @Test fun aHandshakeThatNeverAnswersEndsOnStop() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val held = ArrayList<Socket>()
            thread(isDaemon = true) { while (true) { val s = runCatching { server.accept() }.getOrNull() ?: break; synchronized(held) { held += s } } }
            val host = "127.0.0.1:${server.localPort}"
            val http = ToolHttp(listOf(host), true)
            var error: Throwable? = null
            val request = thread(isDaemon = true) { error = runCatching { http.text("https://$host/", 100) }.exceptionOrNull() }
            Thread.sleep(700)
            http.abort()
            request.join(3_000)
            val alive = request.isAlive
            synchronized(held) { held.forEach { it.close() } }
            assertFalse("Stop did not reach a request stuck in the TLS handshake", alive)
            assertTrue(error.toString(), error != null)
        }
    }

    @Test fun trickledHeadersStillHitTheDeadline() {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                val s = runCatching { server.accept() }.getOrNull() ?: return@thread
                runCatching {
                    s.getInputStream().read(ByteArray(4096))
                    val out = s.getOutputStream()
                    for (b in "HTTP/1.1 200 OK\r\nX-Slow: ".toByteArray() + ByteArray(4000) { 'a'.code.toByte() }) { out.write(b.toInt()); out.flush(); Thread.sleep(50) }
                }
                s.close()
            }
            val http = ToolHttp(listOf("api.example.com"), false, { listOf(InetAddress.getByName("93.184.216.34")) }, open = { _, _ -> Socket("127.0.0.1", server.localPort) }, totalMs = 1_000)
            val start = System.nanoTime()
            try { http.text("https://api.example.com/", 100); fail() } catch (_: ToolStop) {}
            val ms = (System.nanoTime() - start) / 1_000_000
            assertTrue("a 1 s request deadline ended after $ms ms", ms < 3_000)
        }
    }

    @Test fun hostCallsCountTowardsTheTotalBudget() {
        Assume.assumeTrue("build it with tools/tool_js.sh --lib", loaded)
        var calls = 0
        val host = ToolJsHost { _, _ -> calls++; "Rnull".toByteArray() }
        val out = ToolJs.run("function run(i, am) { for (;;) { try { am.log(1) } catch (e) {} } }", "{}", listOf("log"), host, JsLimits(ticksBetweenCalls = 2_000, ticksTotal = 1_000, msBetweenCalls = 5_000))
        assertTrue(out.toString(), out is JsOutcome.Limit)
        assertTrue("$calls host calls with a total budget of 1000", calls <= 1_000)
    }

    private companion object {
        val loaded: Boolean = run {
            val lib = java.io.File("build/hostjs").listFiles { f -> f.name.startsWith("libamtool.") }?.firstOrNull() ?: return@run false
            runCatching { System.load(lib.absolutePath) }.isSuccess
        }
    }
}
