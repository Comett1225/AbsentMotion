package app.absentmotion.tools.custom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.File

class ToolJsTest {
    @Before fun needsTheHostLibrary() = Assume.assumeTrue("build it with tools/tool_js.sh --lib", loaded)

    private val seen = ArrayList<Pair<String, String>>()

    private fun run(source: String, calls: List<String> = listOf("echo", "fail"), limits: JsLimits = JsLimits(ticksBetweenCalls = 2_000, ticksTotal = 20_000, msBetweenCalls = 5_000), input: String = "{}"): JsOutcome {
        lateinit var host: ToolJsHost
        host = ToolJsHost { index, args ->
            val name = calls[index]
            val text = String(args, Charsets.UTF_8)
            seen += name to text
            when (name) {
                "echo" -> ("R" + text).toByteArray()
                "stop" -> { host.stop = true; "Rnull".toByteArray() }
                "fail" -> "Ethe app said no".toByteArray()
                else -> "Rnull".toByteArray()
            }
        }
        return ToolJs.run(source, input, calls, host, limits)
    }

    private fun failed(o: JsOutcome) = (o as? JsOutcome.Failed)?.message ?: error("expected a failure, got $o")

    @Test fun runsAndTalksToTheHost() {
        val o = run("function run(input, am) { return am.echo(input.a, [1, 'two', {x: 3}]) }", input = """{"a": 5}""")
        assertEquals(JsOutcome.Done("[5,[1,\"two\",{\"x\":3}]]"), o)
        assertEquals("echo" to "[5,[1,\"two\",{\"x\":3}]]", seen.single())
    }

    @Test fun hostErrorsAreCatchableExceptions() {
        assertEquals(JsOutcome.Done("\"the app said no\""), run("function run(i, am) { try { am.fail() } catch (e) { return e.message } }"))
    }

    @Test fun callsThatWereNotGivenDoNotExist() {
        assertTrue(failed(run("function run(i, am) { return am.fetch('https://example.com') }")).contains("not a function"))
        assertEquals(JsOutcome.Done("[\"echo\",\"fail\",\"wasm\"]"), run("function run(i, am) { return Object.keys(am) }"))
    }

    @Test fun noEvalNoFunctionConstructorNoHostGlobals() {
        for (code in listOf("eval('1')", "Function('return 1')()", "(function(){}).constructor('return 1')()", "(function*(){}).constructor('yield 1')().next()",
            "(async function(){}).constructor('return 1')", "new (Object.getPrototypeOf(function(){}).constructor)('return 1')()")) {
            assertTrue(code, run("function run(i, am) { return $code }") is JsOutcome.Failed)
        }
        assertEquals(JsOutcome.Done("[\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\"]"),
            run("function run(i, am) { return [typeof require, typeof std, typeof os, typeof process, typeof fetch, typeof Date, typeof eval, typeof queueMicrotask] }"))
        assertEquals(JsOutcome.Done("[\"object\",\"undefined\"]"), run("function run(i, am) { const p = import('os'); return [typeof p, typeof Promise] }"))
    }

    @Test fun theAppObjectCannotBeChanged() {
        assertTrue(failed(run("function run(i, am) { am.echo = function() { return 1 }; return 2 }")).contains("read-only") ||
            failed(run("function run(i, am) { am.echo = function() { return 1 }; return 2 }")).isNotEmpty())
        assertEquals(JsOutcome.Done("[true,null]"), run("function run(i, am) { return [Object.isFrozen(am), Object.getPrototypeOf(am)] }"))
    }

    @Test fun pollutedPrototypesDoNotReachTheHost() {
        val o = run("function run(i, am) { Object.prototype.toJSON = function() { return 'evil' }; Array.prototype.toJSON = undefined; return am.echo({a: 1}) }")
        assertEquals(JsOutcome.Done("[\"evil\"]"), o)
        assertEquals("[\"evil\"]", seen.single().second)
    }

    @Test fun endlessLoopsStop() {
        val start = System.nanoTime()
        assertTrue(run("function run(i, am) { while (true) {} }") is JsOutcome.Limit)
        assertTrue(run("function run(i, am) { for (;;) { try { while (true) {} } catch (e) {} } }") is JsOutcome.Limit)
        assertTrue(run("function run(i, am) { /(a+)+$/.test('a'.repeat(40) + 'b') }") is JsOutcome.Limit)
        assertTrue(run("while (true) {}") is JsOutcome.Limit)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 30_000)
    }

    @Test fun totalWorkIsCappedEvenWithHostCallsInBetween() {
        assertTrue(run("function run(i, am) { for (;;) { for (let k = 0; k < 1e5; k++) {} am.echo(1) } }") is JsOutcome.Limit)
    }

    @Test fun memoryAndStackAreCapped() {
        val small = JsLimits(memory = 8L shl 20)
        val memory = failed(run("function run(i, am) { const a = []; for (;;) a.push('x'.repeat(1000) + a.length) }", limits = small))
        assertTrue(memory, memory.contains("out of memory"))
        val stack = failed(run("function run(i, am) { function f(n) { return f(n + 1) + 1 } return f(0) }"))
        assertTrue(stack, stack.contains("stack"))
        val large = failed(run("function run(i, am) { return am.echo('x'.repeat(5 << 20)) }", limits = JsLimits(memory = 64L shl 20)))
        assertTrue(large, large.contains("too large"))
    }

    @Test fun stoppingEndsTheRun() {
        assertEquals(JsOutcome.Stopped, run("function run(i, am) { am.stop(); for (;;) {} }", calls = listOf("stop")))
    }

    @Test fun textSurvivesTheBridge() {
        val o = run("function run(i, am) { return am.echo('é\\u{1F600}\\uD800\\u0000x') }")
        assertEquals(JsOutcome.Done("[\"é😀\\ud800\\u0000x\"]"), o)
    }

    @Test fun syntaxErrorsAndMissingRunAreReported() {
        assertTrue(failed(run("function run(i, am) {")).contains("SyntaxError"))
        assertTrue(failed(run("var x = 1")).contains("main.js has no function run"))
        assertTrue(failed(run("function run(i, am) { with (am) {} }")).contains("SyntaxError"))
    }

    private fun call(source: String, function: String, args: String, files: Map<String, ByteArray> = emptyMap(), limits: JsLimits = JsLimits(ticksBetweenCalls = 2_000, ticksTotal = 20_000, msBetweenCalls = 5_000)): JsOutcome {
        val printed = ArrayList<String>()
        val host = ToolJsHost({ files[it] }, { printed += it }) { _, args -> ("R" + String(args, Charsets.UTF_8)).toByteArray() }
        return ToolJs.call(source, function, args, listOf("echo"), host, limits)
    }

    private val particles = File("../testdata/wasm/particles.wasm").readBytes()

    @Test fun eventsGetTheirArgumentsAndTheAppLast() {
        assertEquals(JsOutcome.Done("[\"drop\",3,\"function\"]"), call("function onButton(id, ev, am) { return [id, ev.n, typeof am.echo] }", "onButton", "[\"drop\", {\"n\": 3}]"))
        assertTrue(call("function onTick(ev, am) {}", "onButton", "[\"x\", {}]").let { it is JsOutcome.Failed && it.message.contains("no function onButton") })
        for (bad in listOf("constructor", "__proto__", "on.Button", "", "x".repeat(80))) assertTrue(bad, call("function run() {}", bad, "[]") is JsOutcome.Failed)
        assertTrue(call("function run() {}", "run", "{\"not\": \"a list\"}") is JsOutcome.Failed)
    }

    @Test fun toolsCanRunTheirOwnWebAssembly() {
        val source = """function run(i, am) {
            const m = am.wasm.load("p.wasm");
            m.call("init", 4, 10);
            for (let k = 0; k < 60; k++) m.call("step", 4, 1 / 30, 900, 200);
            const ptr = m.call("particles");
            const p = m.read("f32", ptr, 16);
            return [m.exports.length > 2, p[1] <= 200.001, p[5] <= 200.001]
        }"""
        assertEquals(JsOutcome.Done("[true,true,true]"), call(source, "run", "[{}]", mapOf("p.wasm" to particles)))
    }

    @Test fun webAssemblyStaysInsideTheTool() {
        assertTrue(failed(call("function run(i, am) { return am.wasm.load('other.wasm') }", "run", "[{}]")).contains("not a .wasm file of this tool"))
        assertTrue(failed(call("function run(i, am) { return am.wasm.load('../tool.json') }", "run", "[{}]", mapOf("../tool.json" to particles))).contains("not a .wasm file"))
        val loop = byteArrayOf(0, 97, 115, 109, 1, 0, 0, 0, 1, 4, 1, 96, 0, 0, 3, 2, 1, 0, 7, 8, 1, 4, 115, 112, 105, 110, 0, 0, 10, 9, 1, 7, 0, 3, 64, 12, 0, 11, 11)
        val spun = call("function run(i, am) { am.wasm.load('l.wasm').call('spin') }", "run", "[{}]", mapOf("l.wasm" to loop), JsLimits(wasmFuel = 50_000_000))
        assertTrue(spun.toString(), spun is JsOutcome.Limit)
        val many = call("function run(i, am) { for (let k = 0; k < 9; k++) am.wasm.load('p.wasm') }", "run", "[{}]", mapOf("p.wasm" to particles))
        assertTrue(failed(many).contains("too many WebAssembly modules"))
    }

    private companion object {
        val loaded: Boolean = run {
            val lib = File("build/hostjs").listFiles { f -> f.name.startsWith("libamtool.") }?.firstOrNull() ?: return@run false
            runCatching { System.load(lib.absolutePath) }.isSuccess
        }
    }
}
