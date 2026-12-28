@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package app.absentmotion.ui.export

import android.net.Uri
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.absentmotion.R
import app.absentmotion.desk.DeskBack
import app.absentmotion.desk.DeskFiles
import app.absentmotion.desk.DeskMedia
import app.absentmotion.desk.DeskOs
import app.absentmotion.platform.Hint
import app.absentmotion.tools.compressFolder
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Point
import java.awt.RenderingHints
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.dnd.DnDConstants
import java.awt.dnd.DragGestureRecognizer
import java.awt.dnd.DragSource
import java.awt.dnd.DragSourceAdapter
import java.awt.dnd.DragSourceDropEvent
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import java.io.File

private const val HoldMillis = 700L
private const val ManyFiles = 100
private const val KeepMillis = 86_400_000L
private val SequenceBar = 62.dp

internal class FileDrag(val component: Component?, val at: Point, val files: List<File>, val picture: BufferedImage, val scale: Float)

internal object DeskFileDrag {
    var start: (FileDrag) -> Unit = ::startAwtDrag
    var files: List<File> = emptyList()

    fun own(dropped: List<File>) = dropped.isNotEmpty() && files.containsAll(dropped)
}

internal fun draggableFiles(uris: List<Uri>): List<File> {
    val files = uris.mapNotNull { it.toFile() }
    if (files.size != uris.size || files.any { !it.isFile || it.length() == 0L }) return emptyList()
    if (files.size <= ManyFiles) return files
    val folder = files.first().parentFile ?: return files
    val whole = files.all { it.parentFile == folder } && folder.list()?.count { !it.startsWith(".") } == files.size
    return if (whole) listOf(folder) else files
}

internal fun keptWhileDragged(files: List<File>, passing: File, shelf: File): List<File> {
    if (files.none { it.startsWith(passing) }) return files
    val now = System.currentTimeMillis()
    shelf.listFiles()?.filter { now - it.lastModified() > KeepMillis }?.forEach { it.deleteRecursively() }
    val place = File(shelf, now.toString()).apply { mkdirs() }
    return files.map { file ->
        if (!file.isFile) file else runCatching { java.nio.file.Files.createLink(File(place, file.name).toPath(), file.toPath()).toFile() }.getOrDefault(file)
    }
}

@Composable
internal fun DeskFileDragOut(uris: List<Uri>, content: @Composable () -> Unit) {
    if (uris.isEmpty()) content()
    else Hint(stringResource(R.string.desk_export_drag), Modifier.dragFilesOut(uris)) { content() }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun Modifier.dragFilesOut(uris: List<Uri>): Modifier {
    val latest by rememberUpdatedState(uris)
    val scope = rememberCoroutineScope()
    val context = app.absentmotion.platform.LocalContext.current
    val lifted = remember { mutableStateOf(false) }
    var isLifted by lifted
    DeskBack.Handler(isLifted) { isLifted = false }
    return pointerInput(Unit) {
        awaitEachGesture {
            isLifted = false
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val press = currentEvent
            if (down.type != PointerType.Mouse || !press.buttons.isPrimaryPressed || DeskOs.mac && press.keyboardModifiers.isCtrlPressed) return@awaitEachGesture
            if (latest.size > 1 && down.position.y > size.height - SequenceBar.toPx()) return@awaitEachGesture
            val slop = 4.dp.toPx()
            val moved = withTimeoutOrNull(HoldMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || (change.position - down.position).getDistance() > slop) break
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                }
            }
            if (moved != null) return@awaitEachGesture
            val files = draggableFiles(latest)
            if (files.isEmpty()) return@awaitEachGesture
            val scale = density
            val picture: Deferred<BufferedImage> = scope.async(Dispatchers.IO) { runCatching { dragPicture(files, latest.size, scale) }.getOrElse { drawDragPicture(files.first(), latest.size, null, scale) } }
            isLifted = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) break
                if (!isLifted || (change.position - down.position).getDistance() <= 8.dp.toPx()) continue
                val still = draggableFiles(latest)
                if (still.isNotEmpty()) {
                    val image = if (picture.isCompleted) picture.getCompleted() else drawDragPicture(still.first(), latest.size, null, scale)
                    DeskFileDrag.start(event.dragOf(keptWhileDragged(still, compressFolder(context), File(context.cacheDir, "dragged")), image, scale))
                }
                break
            }
            isLifted = false
        }
    }.then(if (isLifted) Modifier.scale(0.96f).alpha(0.7f) else Modifier)
}

private fun PointerEvent.dragOf(files: List<File>, picture: BufferedImage, scale: Float): FileDrag {
    val mouse = nativeEvent as? MouseEvent
    return FileDrag(mouse?.component, mouse?.point ?: Point(), files, picture, scale)
}

internal fun dragTransferable(files: List<File>, linux: Boolean = DeskOs.linux): Transferable {
    val uriList = if (linux) DataFlavor("text/uri-list;class=java.lang.String") else null
    val flavors = listOfNotNull(DataFlavor.javaFileListFlavor, uriList).toTypedArray()
    return object : Transferable {
        override fun getTransferDataFlavors() = flavors.clone()
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in flavors
        override fun getTransferData(flavor: DataFlavor): Any = when (flavor) {
            DataFlavor.javaFileListFlavor -> files
            uriList -> files.joinToString("") { it.toPath().toUri().toASCIIString() + "\r\n" }
            else -> throw UnsupportedFlavorException(flavor)
        }
    }
}

internal class Gesture(source: Component) : DragGestureRecognizer(DragSource.getDefaultDragSource(), source, DnDConstants.ACTION_COPY, null) {
    override fun registerListeners() {}
    override fun unregisterListeners() {}
    fun fire(event: MouseEvent) {
        resetRecognizer()
        appendEvent(event)
        fireDragGestureRecognized(DnDConstants.ACTION_COPY, event.point)
    }
}

private fun startAwtDrag(drag: FileDrag) {
    val source = drag.component ?: return
    val image: Image
    val offset: Point
    if (DeskOs.mac) {
        image = macDragImage(drag.picture, drag.scale)
        offset = Point(-image.getWidth(null) / 2, -image.getHeight(null) / 2)
    } else {
        image = drag.picture
        offset = Point(-drag.picture.width / 2, -drag.picture.height / 2)
    }
    val gesture = Gesture(source)
    gesture.addDragGestureListener { event ->
        DeskFileDrag.files = drag.files
        runCatching {
            event.startDrag(null, if (DragSource.isDragImageSupported()) image else null, offset, dragTransferable(drag.files), object : DragSourceAdapter() {
                override fun dragDropEnd(e: DragSourceDropEvent) { DeskFileDrag.files = emptyList() }
            })
        }.onFailure { DeskFileDrag.files = emptyList() }
    }
    gesture.fire(MouseEvent(source, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK, drag.at.x, drag.at.y, 1, false, MouseEvent.BUTTON1))
}

internal fun macDragImage(picture: BufferedImage, scale: Float): Image {
    val small = BufferedImage((picture.width / scale).toInt().coerceAtLeast(1), (picture.height / scale).toInt().coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
    val g = small.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.drawImage(picture, 0, 0, small.width, small.height, null)
    g.dispose()
    return BaseMultiResolutionImage(small, picture)
}

internal suspend fun dragPicture(files: List<File>, count: Int, scale: Float): BufferedImage {
    val first = files.first()
    val shown = if (first.isDirectory) first.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.minOrNull() ?: first else first
    val video = shown.extension.lowercase() in DeskFiles.videoExtensions
    val thumb = if (video || shown.extension.lowercase() in DeskFiles.imageExtensions) DeskFiles.thumbnail(Uri.fromFile(shown).toString(), video, (128 * scale).toInt())?.toAwtImage() else null
    return drawDragPicture(first, count, thumb, scale)
}

internal fun drawDragPicture(file: File, count: Int, thumb: BufferedImage?, scale: Float): BufferedImage {
    val width = 136
    val height = 112
    val out = BufferedImage((width * scale).toInt(), (height * scale).toInt(), BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.scale(scale.toDouble(), scale.toDouble())
        g.color = Color(28, 30, 38, 235)
        g.fillRoundRect(0, 0, width, height, 14, 14)
        if (thumb != null) {
            val fit = minOf(124.0 / thumb.width, 76.0 / thumb.height)
            val w = (thumb.width * fit).toInt().coerceAtLeast(1)
            val h = (thumb.height * fit).toInt().coerceAtLeast(1)
            g.drawImage(thumb, (width - w) / 2, 6 + (76 - h) / 2, w, h, null)
        } else drawSign(g, file)
        g.color = Color.WHITE
        g.font = Font(Font.DIALOG, Font.PLAIN, 12)
        val name = shortName(file.name, 124) { g.fontMetrics.stringWidth(it) }
        g.drawString(name, (width - g.fontMetrics.stringWidth(name)) / 2f, 101f)
        if (count > 1) {
            val text = count.toString()
            g.font = Font(Font.DIALOG, Font.BOLD, 11)
            val pill = maxOf(20, g.fontMetrics.stringWidth(text) + 10)
            g.color = Color(232, 80, 143)
            g.fillRoundRect(width - pill - 4, 4, pill, 20, 20, 20)
            g.color = Color.WHITE
            g.drawString(text, width - 4 - (pill + g.fontMetrics.stringWidth(text)) / 2f, 18f)
        }
    } finally {
        g.dispose()
    }
    return out
}

private fun drawSign(g: Graphics2D, file: File) {
    g.color = Color(255, 255, 255, 220)
    when {
        file.extension.lowercase() in DeskFiles.soundExtensions ->
            listOf(10, 24, 40, 18, 52, 34, 60, 28, 46, 16, 32, 12).forEachIndexed { i, h -> g.fillRoundRect(27 + i * 7, 44 - h / 2, 4, h, 4, 4) }
        file.isDirectory -> {
            g.fillRoundRect(40, 20, 24, 12, 6, 6)
            g.fillRoundRect(40, 26, 56, 40, 8, 8)
        }
        else -> {
            g.stroke = BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.drawPolygon(intArrayOf(50, 74, 86, 86, 50), intArrayOf(16, 16, 28, 72, 72), 5)
            g.drawPolyline(intArrayOf(74, 74, 86), intArrayOf(16, 28, 28), 3)
        }
    }
}

internal fun shortName(name: String, room: Int, width: (String) -> Int): String {
    if (width(name) <= room) return name
    val end = name.takeLast(minOf(8, name.length))
    var start = name.length - end.length
    while (start > 0 && width(name.take(start) + "…" + end) > room) start--
    return name.take(start) + "…" + end
}
