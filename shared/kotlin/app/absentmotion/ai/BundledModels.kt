package app.absentmotion.ai

import android.content.Context
import java.io.File

internal object BundledModels {
    private const val ROOT = "ai-bundled"

    private fun path(model: AiModel, name: String) = "$ROOT/${model.folder}/$name"

    fun has(context: Context, model: AiModel): Boolean = model.files.all { f ->
        runCatching { context.assets.open(path(model, f.name)).use { true } }.getOrDefault(false)
    }

    fun install(context: Context, model: AiModel, progress: (Float) -> Unit = {}): Boolean {
        if (!has(context, model)) return false
        val dir = model.dir(context).apply { mkdirs() }
        val total = model.bytes.coerceAtLeast(1L).toFloat()
        var copiedTotal = 0L
        val buf = ByteArray(64 * 1024)
        for (f in model.files) {
            val target = File(dir, f.name)
            if (target.length() == f.bytes) {
                copiedTotal += f.bytes
                progress((copiedTotal / total).coerceIn(0f, 1f))
                continue
            }
            val part = File(dir, f.name + ".part")
            val copied = try {
                context.assets.open(path(model, f.name)).use { input ->
                    part.outputStream().use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            copiedTotal += n
                            progress((copiedTotal / total).coerceIn(0f, 1f))
                        }
                    }
                }
                true
            } catch (_: java.io.IOException) {
                false
            }
            if (!copied || !part.renameTo(target)) { part.delete(); return false }
        }
        val ok = model.installed(context)
        if (ok) AiModel.revision++
        return ok
    }
}
