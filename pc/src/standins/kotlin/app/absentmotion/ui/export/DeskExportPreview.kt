package app.absentmotion.ui.export

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.desk.DeskMedia
import app.absentmotion.export.ExportKind
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.home.AtPosition
import app.absentmotion.ui.home.DeskMenuItem
import app.absentmotion.ui.home.DeskPopupMenu
import app.absentmotion.ui.home.onSecondaryPress
import androidx.compose.ui.unit.IntOffset
import app.absentmotion.ui.home.handCursor
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.makeFromFileName
import java.io.File

private const val PreviewSide = 720

@Composable
internal fun DeskExportPreview(kind: ExportKind, uris: List<Uri>, large: Boolean = false, onTap: (() -> Unit)? = null, window: IntRange? = null) {
    var full by remember { mutableStateOf(false) }
    val viewable = kind != ExportKind.Package && kind != ExportKind.Xml && kind != ExportKind.Audio
    val open = if (!viewable || large || window != null) null else onTap ?: { full = true }
    var menuAt by remember { mutableStateOf<IntOffset?>(null) }
    Box(
        Modifier.fillMaxSize().then(if (open != null) Modifier.handCursor().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = open) else Modifier)
            .onSecondaryPress { menuAt = IntOffset(it.x.toInt(), it.y.toInt()) },
    ) {
        when (kind) {
            ExportKind.Video -> MoviePreview(uris.first(), !full, window)
            ExportKind.Gif -> uris.firstOrNull()?.toFile()?.let { GifPreview(it, !full) }
            ExportKind.Frame, ExportKind.FrameAs -> PicturePreview(uris.first())
            ExportKind.Sequence -> SequencePreview(uris)
            ExportKind.Package, ExportKind.Xml, ExportKind.Audio -> FilePreview(uris.first())
        }
        menuAt?.let { at ->
            DeskPopupMenu(AtPosition(at), { menuAt = null }, 160.dp) {
                DeskMenuItem(stringResource(R.string.desk_export_copy), { menuAt = null; copyFiles(uris.mapNotNull { it.toFile() }) }, ChromeIcons.Copy)
            }
        }
    }
    if (full) DeskMediaViewer(kind, uris) { full = false }
}

internal fun copyFiles(files: List<File>): Boolean {
    val kept = files.filter { it.isFile }.ifEmpty { return false }
    val transfer = object : java.awt.datatransfer.Transferable {
        override fun getTransferDataFlavors() = arrayOf(java.awt.datatransfer.DataFlavor.javaFileListFlavor)
        override fun isDataFlavorSupported(flavor: java.awt.datatransfer.DataFlavor) = flavor == java.awt.datatransfer.DataFlavor.javaFileListFlavor
        override fun getTransferData(flavor: java.awt.datatransfer.DataFlavor): Any =
            if (isDataFlavorSupported(flavor)) kept else throw java.awt.datatransfer.UnsupportedFlavorException(flavor)
    }
    return runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(transfer, null) }.isSuccess
}

@Composable
private fun PicturePreview(uri: Uri) {
    val picture by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { org.jetbrains.skia.Image.makeFromEncoded(uri.toFile()!!.readBytes()).toComposeImageBitmap() }.getOrNull() }
    }
    Box(Modifier.fillMaxSize()) { picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }
}

@Composable
private fun SequencePreview(uris: List<Uri>) {
    if (uris.isEmpty()) return
    var index by remember(uris) { mutableIntStateOf(0) }
    val at = index.coerceIn(0, uris.lastIndex)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { PicturePreview(uris[at]) }
        Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(62.dp).clickable(enabled = at > 0) { index = at - 1 }, contentAlignment = Alignment.Center) {
                Icon(ExportIcons.Prev, stringResource(R.string.export_previous), tint = Am.OnScrim.copy(alpha = if (index > 0) 1f else 0.4f))
            }
            Text("${index + 1} / ${uris.size}", Modifier.weight(1f), color = Am.OnScrim, fontSize = 13.sp, textAlign = TextAlign.Center)
            Box(Modifier.size(62.dp).clickable(enabled = index < uris.size - 1) { index++ }, contentAlignment = Alignment.Center) {
                Icon(ExportIcons.Next, stringResource(R.string.export_next), tint = Am.OnScrim.copy(alpha = if (index < uris.size - 1) 1f else 0.4f))
            }
        }
    }
}

@Composable
private fun MoviePreview(uri: Uri, active: Boolean, window: IntRange? = null) {
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri, active) {
        val file = uri.toFile()?.takeIf { active } ?: return@LaunchedEffect
        runInterruptible(Dispatchers.IO) { play(file, window) { frame = it; isActive } }
    }
    Box(Modifier.fillMaxSize()) {
        frame?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

private fun play(file: File, window: IntRange?, show: (ImageBitmap) -> Boolean) {
    val (w, h) = playSize(DeskMedia.probe(file), PreviewSide) ?: return
    while (true) {
        val stream = app.absentmotion.media.MediaEngine.current.play(file, window?.first?.toLong() ?: 0, w, h, window == null)
        val started = System.nanoTime()
        var shown = 0
        var more = true
        try {
            app.absentmotion.platform.playFrames(stream.input, w, h) {
                shown++
                more = show(it)
                more && (window == null || System.nanoTime() - started < (window.last - window.first) * 1_000_000L)
            }
        } finally {
            stream.close()
        }
        if (!more || window == null || shown == 0) return
    }
}

@Composable
internal fun GifPreview(file: File, active: Boolean, maxSide: Int = PreviewSide, modifier: Modifier = Modifier) {
    var frame by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file, active, maxSide) {
        if (!active) return@LaunchedEffect
        runInterruptible(Dispatchers.IO) {
            var started = false
            var nextAt = 0L
            streamGifFrames(file, maxSide) { image, durationMs ->
                val waitMs = if (!started) 0L else (nextAt - System.nanoTime()) / 1_000_000L
                if (waitMs > 0) {
                    if (!isActive || runCatching { Thread.sleep(waitMs) }.isFailure) return@streamGifFrames false
                }
                if (!isActive) return@streamGifFrames false
                frame = image
                val now = System.nanoTime()
                nextAt = (if (!started) now else maxOf(nextAt, now)) + durationMs * 1_000_000L
                started = true
                true
            }
        }
    }
    Box(modifier.fillMaxSize()) {
        frame?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

internal fun streamGifFrames(file: File, maxSide: Int, loop: Boolean = true, show: (ImageBitmap, Int) -> Boolean) {
    if (!file.isFile || maxSide <= 0) return
    val data = (runCatching { Data.makeFromFileName(file.path) }.getOrNull() ?: runCatching { Data.makeFromBytes(file.readBytes()) }.getOrNull()) ?: return
    data.use { bytes ->
        val codec = runCatching { Codec.makeFromData(bytes) }.getOrNull() ?: return
        codec.use { decode ->
            val width = decode.width
            val height = decode.height
            if (width <= 0 || height <= 0) return
            val frames = decode.framesInfo
            val count = frames.size.takeIf { it > 0 } ?: decode.frameCount.coerceAtLeast(1)
            val facts = mapOf("width" to width.toString(), "height" to height.toString())
            val (outW, outH) = if (maxOf(width, height) <= maxSide) width to height else playSize(facts, maxSide) ?: return
            val info = decode.imageInfo.withColorAlphaType(ColorAlphaType.PREMUL)
            val outInfo = info.withWidthHeight(outW, outH)
            val lastUser = IntArray(count) { -1 }
            for (i in 0 until count) {
                val req = frames.getOrNull(i)?.requiredFrame ?: -1
                if (req in 0 until i && i > lastUser[req]) lastUser[req] = i
            }
            val working = Bitmap()
            var saved: Bitmap? = null
            try {
                if (!working.allocPixels(info)) return
                val slots = minOf(count, 3)
                val ring = ArrayList<Bitmap>(slots)
                for (s in 0 until slots) {
                    val slot = Bitmap()
                    if (!slot.allocPixels(outInfo)) {
                        slot.close()
                        return
                    }
                    ring += slot
                }
                val images = Array(slots) { ring[it].asComposeImageBitmap() }
                var nextSlot = 0
                var workingIndex = -1
                var savedIndex = -1
                do {
                    for (i in 0 until count) {
                        val req = frames.getOrNull(i)?.requiredFrame?.takeIf { i > 0 && it in 0 until i } ?: -1
                        if (workingIndex >= 0 && lastUser[workingIndex] > i && savedIndex != workingIndex) {
                            val holder = saved ?: Bitmap().also {
                                if (!it.allocPixels(info)) {
                                    it.close()
                                    return
                                }
                                saved = it
                            }
                            copyOrScale(working, holder)
                            savedIndex = workingIndex
                        }
                        val decoded = when {
                            req == workingIndex && req >= 0 -> runCatching { decode.readPixels(working, i, req) }.isSuccess
                            req == savedIndex && req >= 0 && saved != null -> {
                                copyOrScale(saved!!, working)
                                workingIndex = savedIndex
                                runCatching { decode.readPixels(working, i, req) }.isSuccess
                            }
                            else -> false
                        }
                        if (!decoded) {
                            working.erase(0)
                            if (runCatching { decode.readPixels(working, i) }.isFailure) return
                        }
                        workingIndex = i
                        val slot = nextSlot
                        nextSlot = (nextSlot + 1) % slots
                        copyOrScale(working, ring[slot])
                        val duration = frames.getOrNull(i)?.duration?.coerceAtLeast(20) ?: 100
                        if (!show(images[slot], duration)) return
                    }
                } while (loop && count > 1)
            } finally {
                working.close()
                saved?.close()
            }
        }
    }
}

private fun copyOrScale(src: Bitmap, dst: Bitmap) {
    val from = src.peekPixels() ?: return
    val to = dst.peekPixels() ?: return
    try {
        if (src.width == dst.width && src.height == dst.height) from.readPixels(to)
        else from.scalePixels(to, SamplingMode.LINEAR)
        dst.notifyPixelsChanged()
    } finally {
        from.close()
        to.close()
    }
}

@Composable
private fun FilePreview(uri: Uri) {
    Column(Modifier.fillMaxSize().padding(horizontal = 30.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(ExportIcons.File, null, Modifier.size(72.dp), tint = Am.OnScrim)
        Spacer(Modifier.height(14.dp))
        Text(uri.toFile()?.name ?: uri.toString(), color = Am.OnScrim, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
