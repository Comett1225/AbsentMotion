package app.absentmotion.desk

import app.absentmotion.export.DeskEncoders
import android.content.Context
import android.widget.Toast
import app.absentmotion.R
import app.absentmotion.pc.engine.DesktopNative
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object DeskPreload {
    suspend fun run(app: DeskAppState) {
        if (System.getProperty("am.preload") == "off") return
        withFrameNanos { }
        withFrameNanos { }
        withContext(Dispatchers.IO) {
            runCatching { app.migration }
            runCatching { app.engine.startProblem.await() }
            runCatching { gpuNotice(app.context) }
            runCatching { dropOldArchives() }
            runCatching { DeskEncoders.available }
        }
    }

    private fun gpuNotice(context: Context) {
        if (DesktopNative.gpuState() != 0 || System.getenv("AM_SOFTWARE_RENDER") != null) return
        val prefs = context.getSharedPreferences("desk_gpu", Context.MODE_PRIVATE)
        if (prefs.getBoolean("told", false)) return
        prefs.edit().putBoolean("told", true).apply()
        Toast.makeText(context, context.getString(R.string.desk_gpu_software), Toast.LENGTH_LONG).show()
    }

    private fun dropOldArchives() {
        val current = System.getProperty("am.cdsArchive")?.let(::File) ?: return
        current.parentFile?.listFiles { f -> f.name.startsWith("app-") && (f.extension == "jsa" || ".jsa." in f.name) && !f.name.startsWith(current.name) }?.forEach { it.delete() }
    }
}
