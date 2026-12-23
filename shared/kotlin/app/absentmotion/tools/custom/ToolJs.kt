package app.absentmotion.tools.custom

import androidx.annotation.Keep

internal class ToolJsHost(
    private val files: (String) -> ByteArray? = { null },
    private val printed: (String) -> Unit = {},
    private val answer: (Int, ByteArray) -> ByteArray,
) {
    @Keep @JvmField @Volatile var stop: Boolean = false
    @Volatile var inCall = false
    @Volatile var lastReturn = System.nanoTime()

    @Keep
    fun call(index: Int, args: ByteArray): ByteArray {
        inCall = true
        try {
            return answer(index, args)
        } finally {
            lastReturn = System.nanoTime()
            inCall = false
        }
    }

    @Keep
    fun file(name: String): ByteArray? = runCatching { files(name) }.getOrNull()

    @Keep
    fun print(text: ByteArray) {
        runCatching { printed(String(text, Charsets.UTF_8)) }
    }
}

internal sealed interface JsOutcome {
    data class Done(val json: String) : JsOutcome
    data class Failed(val message: String) : JsOutcome
    data class Limit(val message: String) : JsOutcome
    data object Stopped : JsOutcome
}

internal data class JsLimits(
    val memory: Long = if (is64Bit) 64L shl 20 else 32L shl 20, val stack: Long = 1L shl 20, val ticksBetweenCalls: Long = 20_000, val ticksTotal: Long = 400_000,
    val msBetweenCalls: Long = 20_000, val wasmFuel: Long = 2_000_000_000L, val wasmMemory: Long = if (is64Bit) 64L shl 20 else 32L shl 20, val wasmModules: Long = 4,
) {
    fun array() = longArrayOf(memory, stack, ticksBetweenCalls, ticksTotal, msBetweenCalls, wasmFuel, wasmMemory, wasmModules)

    fun forTool(signed: Boolean, ramBytes: Long): JsLimits = if (!signed || !is64Bit) this else copy(wasmMemory = signedWasmMemory(ramBytes))

    companion object {
        val Event = JsLimits(ticksBetweenCalls = 20_000, ticksTotal = 100_000, msBetweenCalls = 5_000)
    }
}

internal fun signedWasmMemory(ramBytes: Long): Long = when {
    ramBytes >= 6L shl 30 -> 512L shl 20
    ramBytes >= 3L shl 30 -> 256L shl 20
    else -> 128L shl 20
}

private val is64Bit: Boolean = (System.getProperty("os.arch") ?: "").let { "64" in it || it == "aarch64" }

internal object ToolJs {
    private const val GRACE_NS = 3_000_000_000L

    private val loaded = runCatching { System.loadLibrary("amtool") }.isSuccess

    @JvmStatic private external fun nativeRun(source: ByteArray, function: String, args: ByteArray, calls: Array<String>, host: ToolJsHost, limits: LongArray): ByteArray?

    fun run(source: String, input: String, calls: List<String>, host: ToolJsHost, limits: JsLimits = JsLimits()): JsOutcome =
        call(source, "run", "[$input]", calls, host, limits)

    fun call(source: String, function: String, args: String, calls: List<String>, host: ToolJsHost, limits: JsLimits = JsLimits()): JsOutcome {
        var answer: ByteArray? = null
        var failure: Throwable? = null
        val thread = Thread(null, {
            try {
                answer = nativeRun(source.toByteArray(Charsets.UTF_8), function, args.toByteArray(Charsets.UTF_8), calls.toTypedArray(), host, limits.array())
            } catch (e: Throwable) {
                failure = e
            }
        }, "tool", 16L shl 20)
        thread.isDaemon = true
        host.lastReturn = System.nanoTime()
        thread.start()
        var stopSeen = 0L
        while (thread.isAlive) {
            thread.join(250)
            if (!thread.isAlive) break
            val now = System.nanoTime()
            if (host.stop && stopSeen == 0L) stopSeen = now
            if (stopSeen != 0L && now - stopSeen > GRACE_NS) return JsOutcome.Stopped
            if (!host.inCall && now - host.lastReturn > limits.msBetweenCalls * 1_000_000 + GRACE_NS) {
                host.stop = true
                return JsOutcome.Limit("the tool ran too long without doing anything")
            }
        }
        failure?.let { if (it is UnsatisfiedLinkError && !loaded) return JsOutcome.Failed("the tool engine is missing") else throw it }
        val bytes = answer ?: return JsOutcome.Failed("out of memory")
        if (bytes.isEmpty()) return JsOutcome.Failed("out of memory")
        val text = String(bytes, 1, bytes.size - 1, Charsets.UTF_8)
        return when (bytes[0].toInt().toChar()) {
            'R' -> JsOutcome.Done(text)
            'S' -> JsOutcome.Stopped
            'L' -> JsOutcome.Limit(text)
            else -> JsOutcome.Failed(text)
        }
    }
}
