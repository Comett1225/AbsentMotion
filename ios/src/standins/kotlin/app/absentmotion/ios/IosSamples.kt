package app.absentmotion.ios

import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Scene
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object IosSamples {
    suspend fun install(store: ProjectStore, context: android.content.Context, changed: () -> Unit) = withContext(Dispatchers.IO) {
        val marker = File(IosOs.dataDir, "samples-installed")
        val bundled = File(IosOs.bundle, "samples")
        if (marker.exists() || !bundled.isDirectory) return@withContext
        val media = File(context.filesDir, "samples").also { it.mkdirs() }
        File(bundled, "media").listFiles()?.forEach { it.copyTo(File(media, it.name), overwrite = true) }
        val prefix = "file://" + media.absolutePath + "/"
        File(bundled, "scenes").listFiles { f -> f.extension == "xml" }?.sortedByDescending { it.name }?.forEach { file ->
            runCatching { store.create(Scene.parse(file.readText().replace("testdata/media/", prefix))) }
                .onFailure { android.util.Log.e("AMSamples", "cannot add ${file.name}", it) }
        }
        marker.writeText("1")
        withContext(Dispatchers.Main) { changed() }
    }
}
