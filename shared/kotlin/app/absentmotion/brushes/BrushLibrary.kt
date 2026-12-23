package app.absentmotion.brushes

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

class BrushLibrary(context: Context) {
    private val context = context.applicationContext
    private val dir = File(this.context.filesDir, "brushes")
    private val changes = MutableStateFlow(0)
    val revision = changes.asStateFlow()

    fun installed(): List<CustomBrush> = synchronized(Lock) {
        dir.listFiles().orEmpty().filter { it.isFile && it.extension == "ambrush" && it.length() in 1L..BrushFileMaxBytes }
            .sortedByDescending { it.lastModified() }.mapNotNull { file -> runCatching { CustomBrush.decode(file.readBytes()) }.getOrNull() }
    }

    fun has(brush: CustomBrush): Boolean = File(dir, "${brush.id}.ambrush").isFile

    fun add(brushes: List<CustomBrush>): List<Pair<String, BrushProblem>> = synchronized(Lock) {
        val failures = ArrayList<Pair<String, BrushProblem>>()
        dir.mkdirs()
        for (brush in brushes) {
            val target = File(dir, "${brush.id}.ambrush")
            if (target.isFile) { failures += brush.name to BrushProblem.Duplicate; continue }
            val part = File(dir, "${brush.id}.part")
            try {
                val bytes = brush.encode()
                if (bytes.size > BrushFileMaxBytes) { failures += brush.name to BrushProblem.TooLarge; continue }
                part.writeBytes(bytes)
                if (!part.renameTo(target)) failures += brush.name to BrushProblem.Unreadable
            } catch (_: Exception) {
                failures += brush.name to BrushProblem.Unreadable
            } finally {
                part.delete()
            }
        }
        changes.update { it + 1 }
        failures
    }

    fun delete(brush: CustomBrush) {
        synchronized(Lock) { File(dir, "${brush.id}.ambrush").delete() }
        changes.update { it + 1 }
    }

    suspend fun import(uri: Uri): BrushImport = withContext(Dispatchers.IO) {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "brush"
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { readLimited(it, BrushImportMaxBytes) }
        } catch (e: BrushImportError) {
            return@withContext BrushImport(emptyList(), listOf(name to e.problem))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@withContext BrushImport(emptyList(), listOf(name to BrushProblem.Unreadable))
        val found = importBrushes(name, bytes)
        val fresh = found.brushes.distinctBy { it.id }.filterNot(::has)
        val failures = found.failures + found.brushes.filter(::has).map { it.name to BrushProblem.Duplicate } + add(fresh)
        BrushImport(fresh.filter(::has), failures)
    }

    private companion object {
        val Lock = Any()
    }
}
