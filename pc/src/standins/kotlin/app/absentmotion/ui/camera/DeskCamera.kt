package app.absentmotion.ui.camera

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.desk.DeskAsk
import app.absentmotion.desk.DeskOs
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.media.MediaEngine
import app.absentmotion.platform.Hint
import app.absentmotion.ui.home.DeskButton
import app.absentmotion.ui.home.DeskDialogHeader
import app.absentmotion.ui.home.DeskDropdown
import app.absentmotion.ui.home.DeskModal
import app.absentmotion.ui.home.deskPress
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class CameraPhase { Starting, Live, NoCamera, Failed }

class DeskCameraController(private val folder: File, private val scope: CoroutineScope, private val videos: File = folder) {
    var devices by mutableStateOf<CameraDevices?>(null)
        private set
    var video by mutableStateOf<CameraDevice?>(null)
        private set
    var audio by mutableStateOf<CameraDevice?>(null)
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var phase by mutableStateOf(CameraPhase.Starting)
        private set
    var problem by mutableStateOf("")
        private set
    var recording by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var starting by mutableStateOf(false)
        private set
    var startedAt by mutableLongStateOf(0L)
        private set
    private val ring = arrayOfNulls<Pair<org.jetbrains.skia.Bitmap, ImageBitmap>>(3)
    private var slot = 0
    @Volatile private var session: CameraFeed? = null
    @Volatile private var generation = 0
    private var target: File? = null

    fun open() {
        scope.launch {
            val found = withContext(Dispatchers.IO) { stopping?.join(); MediaEngine.current.cameraDevices() }
            devices = found
            video = found.video.firstOrNull()
            audio = found.audio.firstOrNull()
            if (video == null) phase = CameraPhase.NoCamera else begin(null)
        }
    }

    fun choose(device: CameraDevice) {
        if (recording || busy) return
        video = device
        scope.launch { begin(null) }
    }

    private suspend fun begin(record: File?) {
        val chosen = video ?: return
        val old = session
        session = null
        generation++
        val mine = generation
        if (old != null) {
            withContext(NonCancellable + Dispatchers.IO) { old.stop() }
            delay(350)
        }
        if (generation != mine) return
        if (record == null) { phase = CameraPhase.Starting; frame = null }
        try {
            val input = CameraInput(chosen, if (record != null) audio else null)
            withContext(NonCancellable + Dispatchers.IO) {
                val opened = MediaEngine.current.camera(input, record, { pixels, width, height -> if (generation == mine) show(pixels, width, height) }) { _, log ->
                    if (generation == mine && session?.stopping != true) scope.launch { fail(log, record != null) }
                }
                synchronized(this@DeskCameraController) { if (generation == mine) { session = opened; null } else opened }?.let { it.stop(); record?.delete() }
            }
        } catch (e: java.io.IOException) {
            if (generation == mine) {
                problem = e.message.orEmpty()
                phase = CameraPhase.Failed
            }
        }
    }

    private fun show(pixels: ByteArray, width: Int, height: Int) {
        runCatching {
            val info = org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.BGRA_8888, org.jetbrains.skia.ColorAlphaType.OPAQUE)
            org.jetbrains.skia.Image.makeRaster(info, pixels, width * 4).use { image ->
                val next = (slot + 1) % ring.size
                val entry = ring[next]?.takeIf { it.first.width == image.width && it.first.height == image.height } ?: run {
                    val bitmap = org.jetbrains.skia.Bitmap().also { it.allocN32Pixels(image.width, image.height) }
                    (bitmap to bitmap.asComposeImageBitmap()).also { ring[next] = it }
                }
                if (image.readPixels(entry.first)) {
                    slot = next
                    frame = entry.second
                    phase = CameraPhase.Live
                }
            }
        }
    }

    private fun fail(log: String, wasRecording: Boolean) {
        problem = log
        if (wasRecording) {
            recording = false
            target?.delete()
            target = null
        }
        phase = CameraPhase.Failed
    }

    fun retry() { scope.launch { begin(null) } }

    suspend fun photo(): File? {
        if (busy || starting || phase != CameraPhase.Live) return null
        busy = true
        try {
            val active = session
            val bytes = withContext(Dispatchers.IO) {
                active?.photo() ?: ring[slot]?.first?.let { shown -> org.jetbrains.skia.Image.makeFromBitmap(shown).use { it.encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 95)?.use { data -> data.bytes } } }
            } ?: return null
            folder.mkdirs()
            return File(folder, "photo-${System.currentTimeMillis()}.jpg").also { it.writeBytes(bytes) }
        } finally { busy = false }
    }

    fun startRecording() {
        if (recording || busy || starting || phase != CameraPhase.Live) return
        videos.mkdirs()
        val file = File(videos, "video-${System.currentTimeMillis()}.mp4")
        target = file
        starting = true
        scope.launch {
            try {
                begin(file)
                if (target === file && session != null && phase != CameraPhase.Failed) {
                    recording = true
                    startedAt = System.currentTimeMillis()
                } else {
                    if (target === file) target = null
                    file.delete()
                }
            } finally { starting = false }
        }
    }

    suspend fun stopRecording(): File? {
        val file = target ?: return null
        if (busy || starting) return null
        busy = true
        try {
            val active = session
            session = null
            generation++
            val finished = withContext(Dispatchers.IO) { active?.finish() == true }
            recording = false
            target = null
            val kept = file.takeIf { finished && it.isFile && it.length() > 0 }
            if (kept == null) file.delete()
            begin(null)
            return kept
        } finally { busy = false }
    }

    fun close() {
        val active = synchronized(this) { generation++; session.also { session = null } }
        val partial = target.takeIf { (recording || starting) && !busy }
        if (partial != null) { target = null; recording = false }
        if (active != null) stopping = Thread({ active.stop(); partial?.delete() }, "am-camera-stop").apply { start() } else partial?.delete()
    }

    private companion object {
        @Volatile var stopping: Thread? = null
    }
}

@Composable
fun CameraScreen(aspect: Float, onClose: () -> Unit, onCaptured: (Uri, Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val camera = remember { MediaStoreExport(android.content.Desk.context).let { DeskCameraController(it.folder("image/jpeg"), scope, it.folder("video/mp4")) } }
    var video by remember { mutableStateOf(false) }
    var seconds by remember { mutableStateOf(0) }
    var grid by remember { mutableStateOf(false) }
    var timer by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var counting by remember { mutableStateOf<Job?>(null) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { camera.open() }
    DisposableEffect(Unit) { onDispose { camera.close() } }
    LaunchedEffect(camera.recording) {
        seconds = 0
        while (camera.recording) { seconds = ((System.currentTimeMillis() - camera.startedAt) / 1000).toInt(); delay(250) }
    }
    fun fire() {
        if (!video) scope.launch { camera.photo()?.let { onCaptured(Uri.fromFile(it), false) } }
        else if (camera.recording) scope.launch { camera.stopRecording()?.let { onCaptured(Uri.fromFile(it), true) } }
        else camera.startRecording()
    }
    fun shutter() {
        counting?.let { it.cancel(); return }
        if (camera.phase != CameraPhase.Live || camera.busy || camera.starting) return
        if (camera.recording || timer == 0) { fire(); return }
        counting = scope.launch {
            try {
                for (s in timer downTo 1) { countdown = s; delay(1000) }
                countdown = 0
                fire()
            } finally { countdown = 0; counting = null }
        }
    }
    fun close() {
        when {
            camera.busy -> Unit
            camera.recording || camera.starting -> asking = true
            else -> { counting?.cancel(); onClose() }
        }
    }
    val locked = camera.recording || camera.starting || countdown > 0
    DeskModal(::close, onEnter = ::shutter, dismissOnScrim = false) {
        DeskDialogHeader(stringResource(R.string.camera), ::close)
        Column(Modifier.weight(1f).fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black), Alignment.Center) {
                val picture = camera.frame
                picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                if (picture != null && camera.phase == CameraPhase.Live) Canvas(Modifier.fillMaxSize()) {
                    val shown = projectFrame(size.width, size.height, picture.width.toFloat() / picture.height)
                    val crop = projectFrame(shown.width, shown.height, aspect).translate(shown.topLeft)
                    val shade = Color.Black.copy(alpha = 0.55f)
                    drawRect(shade, Offset(shown.left, shown.top), Size(shown.width, crop.top - shown.top))
                    drawRect(shade, Offset(shown.left, crop.bottom), Size(shown.width, shown.bottom - crop.bottom))
                    drawRect(shade, Offset(shown.left, crop.top), Size(crop.left - shown.left, crop.height))
                    drawRect(shade, Offset(crop.right, crop.top), Size(shown.right - crop.right, crop.height))
                    val line = Color.White.copy(alpha = 0.45f)
                    if (grid) for (i in 1..2) {
                        drawLine(line, Offset(crop.left + crop.width * i / 3, crop.top), Offset(crop.left + crop.width * i / 3, crop.bottom), 1.dp.toPx())
                        drawLine(line, Offset(crop.left, crop.top + crop.height * i / 3), Offset(crop.right, crop.top + crop.height * i / 3), 1.dp.toPx())
                    }
                    drawRect(Color.White.copy(alpha = 0.8f), crop.topLeft, crop.size, style = Stroke(1.dp.toPx()))
                }
                when (camera.phase) {
                    CameraPhase.Starting -> Note(stringResource(R.string.desk_camera_starting))
                    CameraPhase.NoCamera -> Note(stringResource(R.string.desk_camera_none))
                    CameraPhase.Failed -> Column(Modifier.padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                        Note(stringResource(R.string.desk_camera_failed))
                        if (camera.problem.isNotBlank()) Text(camera.problem, Modifier.padding(horizontal = 24.dp), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center, maxLines = 3)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (DeskOs.mac || DeskOs.windows) DeskButton(stringResource(R.string.camera_open_settings), { DeskOs.openCameraSettings() })
                            DeskButton(stringResource(R.string.home_save_failed_retry), camera::retry, primary = true)
                        }
                    }
                    CameraPhase.Live -> Unit
                }
                if (countdown > 0) Text("$countdown", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Bold)
                if (camera.recording) Row(Modifier.align(Alignment.TopStart).padding(12.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(Color(0xFFFF3B30)))
                    Text("%02d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60), Modifier.padding(start = 7.dp), color = Color.White, fontSize = 13.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val found = camera.devices
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DeskDropdown(
                        camera.video?.name ?: stringResource(R.string.camera), found?.video.orEmpty(), { it.name }, camera.video, camera::choose, Modifier.fillMaxWidth(),
                        enabled = !locked && (found?.video?.size ?: 0) > 1,
                    )
                    DeskDropdown(
                        camera.audio?.name ?: stringResource(R.string.desk_camera_no_sound), listOf<CameraDevice?>(null) + found?.audio.orEmpty(),
                        { it?.name ?: stringResource(R.string.desk_camera_no_sound) }, camera.audio, { camera.audio = it }, Modifier.fillMaxWidth(),
                        enabled = !locked && video && found?.audio?.isNotEmpty() == true,
                    )
                }
                Toggle(if (timer == 0) CameraIcons.TimerOff else CameraIcons.Timer, if (timer == 0) stringResource(R.string.camera_off) else "$timer s", stringResource(R.string.camera_timer), !locked) {
                    timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }
                }
                Toggle(CameraIcons.Grid, stringResource(if (grid) R.string.camera_on else R.string.camera_off), stringResource(R.string.camera_grid), true) { grid = !grid }
                Row(Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, Am.HomeLine, RoundedCornerShape(10.dp))) {
                    Mode(stringResource(R.string.camera_photo), !video, !locked) { video = false }
                    Mode(stringResource(R.string.camera_video), video, !locked) { video = true }
                }
                Spacer(Modifier.width(8.dp))
                val label = stringResource(if (!video) R.string.camera_take_photo else if (camera.recording) R.string.desk_camera_stop_recording else R.string.camera_start_recording)
                val ready = camera.phase == CameraPhase.Live && !camera.busy && !camera.starting
                Hint(label) {
                    Box(
                        Modifier.size(64.dp).semantics { contentDescription = label }.alpha(if (ready) 1f else 0.4f).clip(CircleShape).border(3.dp, Am.Navy, CircleShape).deskPress(32.dp)
                            .clickable(enabled = ready || counting != null, onClick = ::shutter).padding(7.dp),
                        Alignment.Center,
                    ) {
                        Box(Modifier.fillMaxSize().clip(if (camera.recording) RoundedCornerShape(10.dp) else CircleShape).background(if (video) Color(0xFFFF3B30) else Am.Navy))
                    }
                }
            }
        }
    }
    if (asking) DeskAsk(stringResource(R.string.camera_discard_title), stringResource(R.string.camera_discard_text), onClose = { asking = false }) {
        DeskButton(stringResource(R.string.camera_keep_recording), { asking = false })
        DeskButton(stringResource(R.string.discard), { asking = false; onClose() }, danger = true)
    }
}

internal fun projectFrame(width: Float, height: Float, aspect: Float): Rect {
    if (!(aspect > 0f) || width <= 0f || height <= 0f) return Rect(0f, 0f, width, height)
    val w = minOf(width, height * aspect)
    val h = w / aspect
    return Rect((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
}

@Composable
private fun Toggle(icon: ImageVector, caption: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Hint(description) {
        Column(
            Modifier.size(52.dp).semantics { contentDescription = description }.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(10.dp)).deskPress(10.dp)
                .clickable(enabled = enabled, onClick = onClick),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            androidx.compose.material3.Icon(icon, null, Modifier.size(22.dp), tint = Am.Navy)
            Text(caption, color = Am.HomeInk, fontSize = 11.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 24.dp), color = Color.White, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
}

@Composable
private fun Mode(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).background(if (selected) Am.Navy else Color.Transparent).deskPress().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        Alignment.Center,
    ) { Text(label, color = if (selected) Am.OnNavy else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

internal fun cameraRatio(aspect: Float, portrait: Boolean): Int = 0

internal fun cameraBlocked(granted: Boolean, rationale: Boolean, refusedBefore: Boolean): Boolean = !granted && !rationale && refusedBefore
