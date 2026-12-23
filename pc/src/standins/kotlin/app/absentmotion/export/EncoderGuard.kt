package app.absentmotion.export

import app.absentmotion.engine.GpuGuard
import app.absentmotion.media.FfampNative
import java.io.File
import java.util.concurrent.CompletableFuture

object EncoderGuard {
    const val PROBE = "--encoder-probe"
    @Volatile private var checked = false
    @Volatile private var pending: CompletableFuture<Boolean?>? = null
    @Volatile var software = false
        private set

    fun disabledByEnv(env: (String) -> String? = System::getenv): Boolean =
        !env("FFAMP_NO_SYSTEM_ENCODER").isNullOrEmpty() || !env("FFAMP_NO_VAAPI").isNullOrEmpty()

    fun probed(dir: File, version: String): Boolean =
        !File(dir, "encoder-starting").isFile && runCatching { File(dir, "encoder-probe").readText().trim() == version }.getOrDefault(false)

    fun record(dir: File, version: String, ok: Boolean) {
        runCatching {
            dir.mkdirs()
            if (!ok) File(dir, "encoder-software").writeText(version)
            File(dir, "encoder-probe").writeText(version)
        }
    }

    fun softwareFor(dir: File, version: String, probe: Boolean? = null): Boolean {
        val left = File(dir, "encoder-starting").isFile
        if (left && probe != true) record(dir, version, false)
        return probe == false || (left && probe != true) || runCatching { File(dir, "encoder-software").readText().trim() == version }.getOrDefault(false)
    }

    fun start() {
        if (!app.absentmotion.desk.DeskOs.linux || pending != null) return
        val dir = android.content.Desk.dataDir
        val version = app.absentmotion.desk.DeskInfo.version
        if (probed(dir, version) || disabledByEnv()) return
        val command = GpuGuard.command(PROBE) ?: return
        pending = CompletableFuture.supplyAsync {
            GpuGuard.probe(command, dir, 8000)?.also { record(dir, version, it) }
        }
    }

    fun probeChild() {
        try {
            if (System.getenv("AM_ENCODER_PROBE_CRASH") == "1") {
                val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
                (field.get(null) as sun.misc.Unsafe).getLong(0L)
                Runtime.getRuntime().halt(134)
            }
            FfampNative.encoders()
            Runtime.getRuntime().halt(0)
        } catch (t: Throwable) {
            Runtime.getRuntime().halt(3)
        }
    }

    @Synchronized fun prepare(): Boolean {
        if (!app.absentmotion.desk.DeskOs.linux) return false
        if (disabledByEnv()) { software = true; return true }
        if (checked) return software
        checked = true
        val launched = pending
        val probe = launched?.let { future -> runCatching { future.get() }.getOrNull() }
        val dir = android.content.Desk.dataDir
        val starting = File(dir, "encoder-starting")
        val fallback = (launched != null && probe == null) || softwareFor(dir, app.absentmotion.desk.DeskInfo.version, probe)
        if (fallback) {
            software = true
            runCatching { starting.delete() }
            return true
        }
        runCatching { dir.mkdirs(); starting.writeText("1") }
        return false
    }

    @Synchronized fun finish() {
        if (!app.absentmotion.desk.DeskOs.linux) return
        runCatching { File(android.content.Desk.dataDir, "encoder-starting").delete() }
    }
}
