package app.absentmotion.platform

import androidx.compose.foundation.layout.fillMaxSize
import app.absentmotion.R
import platform.Foundation.writeToFile
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.draw.drawBehind
import app.absentmotion.fonts.composeFamily
import java.io.ByteArrayOutputStream
import java.io.InputStream

typealias Context = android.content.Context
typealias Uri = android.net.Uri
typealias Bitmap = android.graphics.Bitmap
typealias BitmapFactory = android.graphics.BitmapFactory
typealias Color = android.graphics.Color
typealias Matrix = android.graphics.Matrix
typealias Log = android.util.Log
typealias LruCache<K, V> = android.util.LruCache<K, V>
typealias SystemClock = android.os.SystemClock
typealias ContentResolver = android.content.ContentResolver
typealias Toast = android.widget.Toast

object ViewConfiguration {
    fun get(context: Context) = this
    val scaledTouchSlop = 8
    val scaledDoubleTapSlop = 50
    fun getLongPressTimeout() = 500
    fun getDoubleTapTimeout() = 300
    fun getTapTimeout() = 100
}

val LocalContext get() = androidx.compose.ui.platform.LocalContext

fun Bitmap.asImageBitmap(): ImageBitmap = toSkia().asComposeImageBitmap()

private val astralReference = Regex("&#(?:[xX]([0-9A-Fa-f]{1,8})|([0-9]{1,8}));")

internal fun decodeAstralReferences(xml: String): String {
    if (!xml.contains("&#")) return xml
    return astralReference.replace(xml) { m ->
        val code = m.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: m.groupValues[2].toIntOrNull()
        if (code != null && code in 0x10000..0x10FFFF) Character.toChars(code).concatToString() else m.value
    }
}

fun xmlParser(): org.xmlpull.v1.XmlPullParser = org.xmlpull.v1.SimpleXmlParser().apply {
    runCatching { setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true) }
    runCatching { setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = app.absentmotion.ios.IosBack.Handler(enabled, onBack)

fun versionName(context: Context): String = app.absentmotion.ios.IosInfo.version

@Composable
fun appVersion(): String = app.absentmotion.ios.IosInfo.version

@Composable
fun SceneSurface(engine: app.absentmotion.engine.EngineThread, divisor: Int, size: IntSize, modifier: Modifier, stillKey: Any? = null, onView: (Any) -> Unit = {}) {
    remember(engine) { onView(engine); 0 }
    val token = remember { Any() }
    androidx.compose.runtime.DisposableEffect(engine, token) { onDispose { engine.detachDesktop(token) } }
    androidx.compose.runtime.DisposableEffect(engine, token, divisor, size) {
        engine.attachDesktop(token, divisor, size)
        onDispose {}
    }
    Box(modifier.drawBehind {
        val frame = engine.frame ?: return@drawBehind
        val box = this.size
        val s = minOf(box.width / frame.width, box.height / frame.height)
        val w = Math.round(frame.width * s)
        val h = Math.round(frame.height * s)
        drawImage(frame, dstOffset = IntOffset(Math.round((box.width - w) / 2), Math.round((box.height - h) / 2)), dstSize = IntSize(w, h))
    })
}

fun fontFamily(library: app.absentmotion.fonts.FontLibrary, name: String) = library.composeFamily(name)

fun DrawScope.drawLiveStroke(path: DrawPath, filled: Boolean, color: Int, width: Float, opacity: Float, matrix: Matrix, eraser: Boolean, softness: Float = 0f) {
    val v = matrix.v
    val paint = org.jetbrains.skia.Paint().apply {
        isAntiAlias = true
        this.color = if (eraser) 0x66FFFFFF else androidx.compose.ui.graphics.Color(color).let { it.copy(alpha = it.alpha * opacity) }.toArgb()
        if (!filled) {
            mode = org.jetbrains.skia.PaintMode.STROKE
            strokeWidth = width
            strokeCap = org.jetbrains.skia.PaintStrokeCap.ROUND
            strokeJoin = org.jetbrains.skia.PaintStrokeJoin.ROUND
        }
        if (softness > 0f) maskFilter = org.jetbrains.skia.MaskFilter.makeBlur(org.jetbrains.skia.FilterBlurMode.NORMAL, softness)
    }
    drawIntoCanvas { canvas ->
        val c = canvas.nativeCanvas
        c.save()
        c.concat(org.jetbrains.skia.Matrix33(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]))
        c.drawPath(path.path.asSkiaPath(), paint)
        c.restore()
    }
    paint.close()
}

suspend fun slotPicture(context: Context, uri: String, video: Boolean): ImageBitmap? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val parsed = Uri.parse(uri)
            val file = parsed.toFile()
            if (video) {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    if (file != null) retriever.setDataSource(file.path) else retriever.setDataSource(context, parsed)
                    retriever.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 288, 288)?.asImageBitmap()
                } finally {
                    retriever.release()
                }
            } else {
                sampledBitmap(288) { context.contentResolver.openInputStream(parsed) }?.asImageBitmap()
            }
        }.getOrNull()
    }

object ActivityResultContracts {
    fun OpenDocument() = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    fun OpenMultipleDocuments() = androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
}

@Composable
fun <I, O> rememberLauncherForActivityResult(contract: androidx.activity.result.contract.ActivityResultContract<I, O>, onResult: (O) -> Unit) =
    androidx.activity.compose.rememberLauncherForActivityResult(contract, onResult)

internal fun android.media.MediaFormat.intOr(key: String, default: Int): Int = if (containsKey(key)) getInteger(key) else default
internal fun android.media.MediaFormat.numberOf(key: String): Number? = getNumber(key)
internal val android.media.MediaCodecInfo.hardware: Boolean get() = false
internal val android.media.MediaCodecInfo.alias: Boolean get() = false
internal val android.content.pm.PackageInfo.versionCodeLong: Long get() = versionCode.toLong()
internal fun android.media.MediaMetadataRetriever.scaledFrame(timeUs: Long, option: Int, width: Int, height: Int): Bitmap? = getScaledFrameAtTime(timeUs, option, width, height)

internal fun android.media.MediaMetadataRetriever.tileFrame(timeUs: Long, nearUs: Long, width: Int, height: Int): Bitmap? = tileAt(timeUs, nearUs, width, height)
internal fun webpFormat(lossless: Boolean) = if (lossless) android.graphics.Bitmap.CompressFormat.WEBP_LOSSLESS else android.graphics.Bitmap.CompressFormat.WEBP_LOSSY

class MediaPicker(private val launchBlock: () -> Unit) { fun launch() = launchBlock() }

@Composable
fun rememberVideosPicker(onResult: (List<Uri>) -> Unit): MediaPicker {
    val latest by rememberUpdatedState(onResult)
    return remember { MediaPicker { app.absentmotion.ios.IosPick.media(1, true) { latest(it) } } }
}

@Composable
fun rememberMediaPicker(videoOnly: Boolean = false, imageOnly: Boolean = false, onResult: (Uri?) -> Unit): MediaPicker {
    val latest by rememberUpdatedState(onResult)
    return remember(videoOnly, imageOnly) { MediaPicker { app.absentmotion.ios.IosPick.media(if (videoOnly) 1 else if (imageOnly) 2 else 0, false) { latest(it.firstOrNull()) } } }
}

class DocumentPicker(private val launchBlock: () -> Unit) { fun launch() = launchBlock() }

@Composable
fun rememberDocumentPicker(onResult: (Uri?) -> Unit): DocumentPicker {
    val latest by rememberUpdatedState(onResult)
    return remember { DocumentPicker { app.absentmotion.ios.IosPick.files(listOf("*/*"), false) { latest(it.firstOrNull()) } } }
}

fun wheel(onScroll: (delta: androidx.compose.ui.geometry.Offset, at: androidx.compose.ui.geometry.Offset, zoom: Boolean) -> Unit): Modifier =
    Modifier.composed {
        val latest by rememberUpdatedState(onScroll)
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val change = event.changes.firstOrNull() ?: continue
                    latest(change.scrollDelta, change.position, event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed)
                    change.consume()
                }
            }
        }
    }

fun previewWheel(onScroll: (delta: androidx.compose.ui.geometry.Offset, at: androidx.compose.ui.geometry.Offset, zoom: Boolean, alt: Boolean, shift: Boolean) -> Unit): Modifier =
    Modifier.composed {
        val latest by rememberUpdatedState(onScroll)
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val change = event.changes.firstOrNull() ?: continue
                    val keys = event.keyboardModifiers
                    latest(change.scrollDelta, change.position, keys.isCtrlPressed || keys.isMetaPressed, keys.isAltPressed, keys.isShiftPressed)
                    change.consume()
                }
            }
        }
    }

fun makeBitmap(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height)
fun recycleBitmap(bitmap: Bitmap) = bitmap.recycle()
fun exportWork(): Long = runCatching { app.absentmotion.pc.engine.DesktopNative.worked() }.getOrDefault(0L)

fun encodeRgba(pixels: ByteArray, width: Int, height: Int, settings: app.absentmotion.export.ExportSettings, reuse: Bitmap?, out: java.io.OutputStream) {
    val kind = settings.image
    val source = if (kind.alpha) pixels else app.absentmotion.export.ImageEncode.flatten(pixels, settings.background, pixels)
    if (kind == app.absentmotion.export.ImageKind.Bmp) return app.absentmotion.export.ImageEncode.bmp(source, width, height, out)
    val webp = kind == app.absentmotion.export.ImageKind.Webp || kind == app.absentmotion.export.ImageKind.WebpLossless
    val data = if (webp) org.jetbrains.skia.Image.makeRaster(org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.RGBA_8888, org.jetbrains.skia.ColorAlphaType.UNPREMUL), source, width * 4).use { image -> image.encodeToData(org.jetbrains.skia.EncodedImageFormat.WEBP, if (kind.lossy) settings.imageQuality else 100)?.use { it.bytes } } else {
        val format = if (kind == app.absentmotion.export.ImageKind.Jpeg) org.jetbrains.skia.EncodedImageFormat.JPEG else org.jetbrains.skia.EncodedImageFormat.PNG
        val info = org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.RGBA_8888, org.jetbrains.skia.ColorAlphaType.UNPREMUL)
        org.jetbrains.skia.Image.makeRaster(info, source, width * 4).use { image -> image.encodeToData(format, if (kind.lossy) settings.imageQuality else 100)?.use { it.bytes } }
    }
    app.absentmotion.export.exportCheck(data != null) {
        app.absentmotion.i18n.txt(app.absentmotion.R.string.export_error_encode_image, app.absentmotion.i18n.txt(kind.label))
    }
    out.write(data!!)
}

@Composable
fun ExportBars(dark: Boolean, running: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(running) { view.keepScreenOn = running; onDispose { view.keepScreenOn = false } }
}

internal const val MAX_SHARED_PICTURES = 500

fun shareExport(context: Context, result: app.absentmotion.export.ExportResult) = app.absentmotion.ios.IosExports.share(result)

fun stagedExportDir(context: Context): java.io.File? = null

fun stagedExportUri(context: Context, file: java.io.File): Uri = Uri.fromFile(file)

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun ExportMediaPreview(kind: app.absentmotion.export.ExportKind, uris: List<Uri>, large: Boolean = false, onTap: (() -> Unit)? = null, window: IntRange? = null) {
    val native = app.absentmotion.ios.IosHost.native
    val path = uris.firstOrNull()?.path
    val fill = Modifier.fillMaxSize()
    when {
        native == null || path == null -> app.absentmotion.ui.export.ExportMediaPreview(kind, uris, large, onTap, window)
        kind == app.absentmotion.export.ExportKind.Video -> androidx.compose.ui.viewinterop.UIKitViewController(
            factory = { native.videoPlayer(path) }, modifier = fill, onRelease = { native.releasePlayer(it) },
        )
        kind == app.absentmotion.export.ExportKind.Gif -> androidx.compose.ui.viewinterop.UIKitView(factory = { native.gifView(path) }, modifier = fill)
        else -> app.absentmotion.ui.export.ExportMediaPreview(kind, uris, large, onTap)
    }
}

fun effectsMessageOnHome() = false

fun exportScope(own: kotlinx.coroutines.CoroutineScope): kotlinx.coroutines.CoroutineScope = own.also { app.absentmotion.ios.IosHost.native?.exportStarted() }

fun exportEngine(engine: app.absentmotion.engine.EngineThread): app.absentmotion.engine.EngineThread = engine

fun exportDone(result: app.absentmotion.export.ExportResult) = app.absentmotion.ios.IosExports.toPhotos(result)

fun exportGpuPaused(): Boolean = app.absentmotion.ios.IosHost.native?.exportGpuPaused() == true

const val platformSdk: Int = Int.MAX_VALUE

object PlatformFeatures {
    const val proxies = false
    const val desktop = false
    const val desktopAi = true
    const val ai = true
    val aiFaces = true
    val dragPastEdge = false
    const val timelineSideButtons = false
    const val camera = true
    const val tools = true
    const val userFiles = true
    const val linkFolders = true
    const val deviceSend = false
    val ffamp: Boolean = false
    const val opticalFlow = false
    const val exportFolders = false
    const val graphicsChoice = false
}

fun textFieldFocused(): Boolean = false

fun weakComputer(): Boolean = false

fun systemDark(context: Context): Boolean = app.absentmotion.ios.IosOs.systemDark()

@androidx.compose.runtime.Composable
fun systemDarkLive(): Boolean {
    val first = androidx.compose.runtime.remember { app.absentmotion.ios.IosOs.systemDark() }
    return androidx.compose.runtime.produceState(first) {
        while (true) {
            kotlinx.coroutines.delay(2000)
            value = app.absentmotion.ios.IosOs.systemDark()
        }
    }.value
}

fun Modifier.resizeCursor(horizontal: Boolean = true): Modifier =
    this

fun dragPastEdgeNow(horizontal: Boolean = true, vertical: Boolean = true) = Unit

fun dragPastEdge(horizontal: Boolean = true, vertical: Boolean = true): Modifier = Modifier.pointerInput(horizontal, vertical) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
        if (down.type == androidx.compose.ui.input.pointer.PointerType.Mouse) dragPastEdgeNow(horizontal, vertical)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Hint(text: String, content: @Composable () -> Unit) = Hint(text, Modifier, content)

@Composable
fun Hint(text: String, modifier: Modifier, content: @Composable () -> Unit) = Box(modifier) { content() }

fun linkFolderLabel(): String = app.absentmotion.i18n.AppText.get(R.string.desk_link_folder)

val NameLabelWindow = androidx.compose.ui.window.PopupProperties(focusable = false)

fun libraryFolderName(uri: android.net.Uri): String? = null

fun removeFromLibrary(uri: android.net.Uri, unlinkFolder: Boolean) = Unit

fun linkMediaFolder() = app.absentmotion.ios.IosFolders.link()

fun libraryFilePath(uri: android.net.Uri): String = uri.toFile()?.path.orEmpty()

fun libraryFolders(): List<String> = app.absentmotion.ios.IosFolders.folders()

fun pinnedLibraryFolders(): Set<String> = emptySet()

fun pinLibraryFolder(path: String, pin: Boolean) = Unit

fun unlinkLibraryFolder(path: String) = app.absentmotion.ios.IosFolders.unlink(path)

fun revealLibraryFolder(path: String) {}

fun revealFolderLabel(): String = app.absentmotion.ios.IosOs.revealLabel

internal const val CAPTION_MODEL_NAME = "ggml-small-q8_0.bin"
internal const val CAPTION_MODEL_BYTES = 264_464_607L
internal fun loadCaptionLibrary() {}
internal fun captionCpuLevel(cpuinfo: String): Int = 0

internal fun captionTextHeight(fonts: app.absentmotion.fonts.FontLibrary, text: String, font: String, size: Float, wrap: Int): Float {
    val measurer = androidx.compose.ui.text.TextMeasurer(androidx.compose.ui.text.font.createFontFamilyResolver(), androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr)
    return measurer.measure(text, androidx.compose.ui.text.TextStyle(fontFamily = fonts.composeFamily(font), fontSize = androidx.compose.ui.unit.TextUnit(size * 3f, androidx.compose.ui.unit.TextUnitType.Sp), textAlign = androidx.compose.ui.text.style.TextAlign.Center), constraints = androidx.compose.ui.unit.Constraints(maxWidth = wrap.coerceAtLeast(1))).size.height.toFloat()
}

internal fun fontPreviewStyle(): androidx.compose.ui.text.PlatformTextStyle? = null

internal fun touchPressure(pressure: Float): Float = if (pressure.isNaN() || pressure <= 0f) 1f else pressure.coerceIn(0f, 1f)

internal fun readPreviewPixel(surface: Any?, x: Float, y: Float, complete: (Int?) -> Unit) {
    val engine = surface as? app.absentmotion.engine.EngineThread
    complete(engine?.pixelAt(x, y))
}

internal fun captionDownloadDescription(context: Context, name: String, bytes: Long) =
    context.getString(app.absentmotion.R.string.platform_caption_download, name, app.absentmotion.export.formatBytes(bytes))

class Speech(private val context: Context) {
    val noVoices: Int get() = app.absentmotion.R.string.voice_none_offline
    private val native get() = app.absentmotion.ios.IosHost.native
    suspend fun voices(): List<app.absentmotion.ui.editor.SpeechVoice> = native?.speechVoices().orEmpty().mapNotNull { row ->
        row.split('\t').takeIf { it.size >= 3 }?.let { app.absentmotion.ui.editor.SpeechVoice(it[0], it[1], it[2]) }
    }
    fun preview(text: String, voice: app.absentmotion.ui.editor.SpeechVoice, rate: Float, pitch: Float) { native?.speak(text, voice.id, rate, pitch) }
    suspend fun toFile(text: String, voice: app.absentmotion.ui.editor.SpeechVoice, rate: Float, pitch: Float): Uri {
        val file = app.absentmotion.ai.aiFile(context, "wav")
        val done = kotlinx.coroutines.CompletableDeferred<Boolean>()
        native?.speechToFile(text, voice.id, rate, pitch, file.path) { ok -> done.complete(ok) } ?: done.complete(false)
        if (!done.await() || !file.isFile || file.length() == 0L) throw java.io.IOException("Text to Speech made no sound")
        return Uri.fromFile(file)
    }
    fun close() { native?.stopSpeaking() }
    companion object { val MAX_CHARS = 4000 }
}

@Composable
fun DialogStatusBarIcons(darkIcons: Boolean) {}

fun sheetDialogProperties() = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)

@androidx.compose.runtime.Composable
fun InstantSheet() {}

internal fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

internal fun InputStream.readInto(target: ByteArray, offset: Int, length: Int): Int {
    var done = 0
    while (done < length) {
        val n = read(target, offset + done, length - done)
        if (n < 0) break
        done += n
    }
    return done
}

internal fun InputStream.drain() {
    val buffer = ByteArray(8192)
    while (true) if (read(buffer) < 0) return
}

internal fun fitBitmap(full: Bitmap, width: Int, height: Int): Bitmap {
    val scale = minOf(width.toFloat() / full.width, height.toFloat() / full.height)
    if (scale >= 1f) return full
    return Bitmap.createScaledBitmap(full, maxOf(1, Math.round(full.width * scale)), maxOf(1, Math.round(full.height * scale)), true)
}

internal fun sampledBitmap(maxSide: Int, open: () -> InputStream?): Bitmap? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / maxSide) }
    return open()?.use { BitmapFactory.decodeStream(it, null, options) }
}

internal class StorageAccess {
    fun ready(retry: () -> Unit): Boolean = true
    fun answered(allowed: Boolean) {}
}

@Composable
internal fun rememberStorageAccess(): StorageAccess = remember { StorageAccess() }

internal fun deviceSounds(context: Context): List<app.absentmotion.audio.DeviceAudio> = emptyList()

internal fun readSoundCover(context: Context, source: app.absentmotion.audio.SoundCoverSource, size: Int): Bitmap? =
    Uri.parse(source.uri).toFile()?.let { app.absentmotion.media.FfampEngine.cover(it, size) }?.let { Bitmap(it) }

fun revealDeskFile(uri: android.net.Uri) {}

internal fun loadNoiseLibrary() {}

internal suspend fun desktopReverse(context: android.content.Context, layer: app.absentmotion.model.Layer, media: app.absentmotion.model.MediaDeclaration, progress: app.absentmotion.ai.AiProgress): app.absentmotion.ai.ReversedClip = app.absentmotion.ai.desktopReverse(context, layer, media, progress)

internal suspend fun desktopVideoMatte(context: android.content.Context, layer: app.absentmotion.model.Layer, media: app.absentmotion.model.MediaDeclaration, side: Int, keep: List<app.absentmotion.ai.Tap>, progress: app.absentmotion.ai.AiProgress): app.absentmotion.ai.VideoMatte = app.absentmotion.ai.desktopVideoMatte(context, layer, media, side, keep, progress)

internal fun loadAiLibrary() {}

internal suspend fun desktopRewriteVideo(context: android.content.Context, job: app.absentmotion.ai.VideoJob, progress: app.absentmotion.ai.AiProgress, work: app.absentmotion.ai.FrameWork): app.absentmotion.ai.AiMedia = app.absentmotion.ai.desktopRewriteVideo(context, job, progress, work)

internal suspend fun desktopClipSmooth(context: android.content.Context, engine: app.absentmotion.engine.EngineThread, layer: app.absentmotion.model.Layer, media: app.absentmotion.model.MediaDeclaration, fps: Int, smoothing: app.absentmotion.export.Smoothing, progress: app.absentmotion.ai.AiProgress): app.absentmotion.ai.AiMedia = app.absentmotion.ai.desktopClipSmooth(context, layer, media, fps, smoothing, engine, progress)

internal suspend fun desktopSlowmo(context: android.content.Context, engine: app.absentmotion.engine.EngineThread?, uri: String, media: app.absentmotion.model.MediaDeclaration, fromMs: Int, spanMs: Int, options: app.absentmotion.ai.SlowmoOptions, upright: Boolean, progress: app.absentmotion.ai.AiProgress): app.absentmotion.ai.AiMedia = app.absentmotion.ai.desktopSlowmo(context, uri, media, fromMs, spanMs, options, upright, engine, progress)

internal fun desktopFaces(argb: IntArray, width: Int, height: Int, turn: Int): List<app.absentmotion.ai.FaceBox> = app.absentmotion.ai.desktopFaces(argb, width, height, turn)

internal fun systemSubjects(argb: IntArray, width: Int, height: Int, orientation: Int): ByteArray? = app.absentmotion.ai.macSubjects(argb, width, height, orientation)

internal fun desktopCutout(handle: Long, bitmap: android.graphics.Bitmap, size: Int): Int = app.absentmotion.ai.DeskAiNative.cutout(handle, bitmap, size)

internal suspend fun desktopGifVideo(context: Context, uri: Uri): app.absentmotion.media.GifVideo? = app.absentmotion.media.convertDesktopGif(context, uri)


fun rawFrameImage(rgba: ByteArray, width: Int, height: Int): ImageBitmap = org.jetbrains.skia.Bitmap().apply {
    installPixels(org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.RGBA_8888, org.jetbrains.skia.ColorAlphaType.UNPREMUL), rgba, width * 4)
    setImmutable()
}.asComposeImageBitmap()

fun playFrames(input: java.io.InputStream, width: Int, height: Int, show: (ImageBitmap) -> Boolean) {
    val info = org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.RGBA_8888, org.jetbrains.skia.ColorAlphaType.UNPREMUL)
    val ring = Array(3) { org.jetbrains.skia.Bitmap() }
    val bytes = ByteArray(width * height * 4)
    var next = 0
    while (input.readNBytes(bytes, 0, bytes.size) == bytes.size) {
        val bitmap = ring[next]
        next = (next + 1) % ring.size
        bitmap.installPixels(info, bytes, width * 4)
        bitmap.setImmutable()
        if (!show(bitmap.asComposeImageBitmap())) return
    }
}

fun releaseFrameImage(image: ImageBitmap) {
    app.absentmotion.ios.Main.post { runCatching { image.asSkiaBitmap().close() } }
}

fun videoDownloader(): app.absentmotion.tools.VideoFetcher = NoVideoFetcher

fun bundleStore(context: android.content.Context, folder: String?): app.absentmotion.export.ExportStore? =
    folder?.let { app.absentmotion.export.BundleFolder(java.io.File(it)) }

fun folderLabel(context: android.content.Context, folder: String): String = homeShort(folder)

internal fun homeShort(folder: String): String {
    val home = System.getProperty("user.home").orEmpty().ifEmpty { return folder }
    val path = runCatching { java.nio.file.Path.of(folder).normalize() }.getOrNull() ?: return folder
    val base = java.nio.file.Path.of(home).normalize()
    if (false || !path.startsWith(base)) return folder
    return if (path == base) "~" else "~/" + base.relativize(path).toString()
}

fun folderReachable(context: android.content.Context, folder: String): Boolean =
    java.io.File(folder).let { it.isDirectory && java.nio.file.Files.isWritable(it.toPath()) }

fun forgetFolder(context: android.content.Context, folder: String) = Unit

@androidx.compose.runtime.Composable
fun rememberFolderPicker(start: String?, title: String, onPicked: (String) -> Unit): () -> Unit {
    return { Unit }
}

fun mediaTrouble(context: Context, uri: android.net.Uri): String? =
    uri.toFile()?.let { file -> runCatching { app.absentmotion.media.MediaEngine.current.trouble(file) }.getOrNull() }?.let { context.getString(it) }

internal fun systemFontFamily(file: java.io.File): String? = android.graphics.fonts.SystemFonts.familyOf(file)

internal fun engineOpensFont(bytes: ByteArray, faces: Int): Boolean = true

fun markLayerCopy() = Unit

fun layerCopyOnClipboard(context: Context?): Boolean = false

internal suspend fun clipboardMedia(context: Context): app.absentmotion.ui.editor.Incoming? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
    val board = platform.UIKit.UIPasteboard.generalPasteboard
    if (board.numberOfItems == 0L) return@withContext null
    val original = pastedData(board, "com.compuserve.gif" to "gif", "public.jpeg" to "jpg", "public.png" to "png")
    val image = if (original == null) board.image else null
    val picked = original ?: image?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { platform.UIKit.UIImagePNGRepresentation(it) } }?.let { it to "png" }
    if (picked != null) {
        val out = java.io.File(mediaInbox(context).apply { mkdirs() }, "pasted-${System.currentTimeMillis()}.${picked.second}")
        if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { picked.first.writeToFile(out.path, true) }) return@withContext app.absentmotion.ui.editor.Incoming(listOf(android.net.Uri.fromFile(out)))
    }
    app.absentmotion.ui.editor.Incoming(links = app.absentmotion.ui.editor.mediaLinks(null, board.URL?.absoluteString, board.string))
}

fun mediaInbox(context: Context): java.io.File = java.io.File(context.filesDir, "pasted")

fun addToLibrary(uris: List<android.net.Uri>) = Unit

private object NoVideoFetcher : app.absentmotion.tools.VideoFetcher {
    override val available = false
    override val revision: kotlinx.coroutines.flow.StateFlow<Int> = kotlinx.coroutines.flow.MutableStateFlow(0)
    override val downloadBytes = 0L
    override val av1Hardware = false
    override fun installed(context: Context) = false
    override fun storedBytes(context: Context) = 0L
    override fun remove(context: Context) {}
    override suspend fun install(context: Context, progress: (Float) -> Unit) = throw UnsupportedOperationException("The video downloader is not on iOS")
    override suspend fun updateIfDue(context: Context) {}
    override suspend fun warmUp(context: Context) {}
    override suspend fun check(context: Context, url: String): app.absentmotion.tools.LinkInfo = throw UnsupportedOperationException("The video downloader is not on iOS")
    override suspend fun thumbnail(urls: List<String>): androidx.compose.ui.graphics.ImageBitmap? = null
    override suspend fun download(context: Context, url: String, info: app.absentmotion.tools.LinkInfo, mode: app.absentmotion.tools.SaveMode, choice: Int, progress: (Float) -> Unit): List<app.absentmotion.tools.SavedMedia> = emptyList()
}

internal suspend fun copyPictureToClipboard(context: Context, picture: java.io.File): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
    val image = platform.UIKit.UIImage.imageWithContentsOfFile(picture.path) ?: return@withContext false
    platform.UIKit.UIPasteboard.generalPasteboard.image = image
    true
}

fun clipboardPicture(context: android.content.Context): android.net.Uri? {
    val board = platform.UIKit.UIPasteboard.generalPasteboard
    if (!board.hasImages) return null
    val (data, kind) = pastedData(board, "public.jpeg" to "jpg", "public.png" to "png", "public.heic" to "heic", "com.compuserve.gif" to "gif")
        ?: board.image?.let { platform.UIKit.UIImagePNGRepresentation(it) }?.let { it to "png" } ?: return null
    val out = java.io.File(context.cacheDir, "clipboard-picture.$kind")
    return if (data.writeToFile(out.path, true)) android.net.Uri.fromFile(out) else null
}

private fun pastedData(board: platform.UIKit.UIPasteboard, vararg types: Pair<String, String>): Pair<platform.Foundation.NSData, String>? =
    types.firstNotNullOfOrNull { (type, kind) -> board.dataForPasteboardType(type)?.let { it to kind } }

fun takeQrPhoto(onPhoto: (android.net.Uri) -> Unit): Boolean {
    if (app.absentmotion.ios.IosHost.native == null) return false
    app.absentmotion.ios.IosPick.camera { file, _ -> if (file != null) onPhoto(android.net.Uri.fromFile(file)) }
    return true
}

internal fun encodeFrames(context: android.content.Context, out: java.io.File, width: Int, height: Int, fps: Float, count: Int, stopped: () -> Boolean, frame: (Int) -> IntArray): Boolean {
    val w = maxOf(2, width and 1.inv())
    val h = maxOf(2, height and 1.inv())
    val settings = app.absentmotion.export.ExportSettings(minOf(w, h), kotlin.math.round(fps).toInt().coerceIn(1, 120), app.absentmotion.export.Codec.H264)
    val encoder = app.absentmotion.export.DeskEncoders.video(app.absentmotion.export.Codec.H264).firstOrNull { app.absentmotion.export.DeskEncoders.works(it, settings, w, h) } ?: return false
    val log = java.io.File.createTempFile("encode", ".log")
    val sink = try {
        app.absentmotion.media.MediaEngine.current.videoExport(encoder, settings, w, h, null, out, log)
    } catch (t: Throwable) {
        log.delete()
        throw t
    }
    try {
        val bytes = ByteArray(w * h * 4)
        for (i in 0 until count) {
            if (stopped()) return false
            val argb = frame(i)
            for (y in 0 until h) for (x in 0 until w) {
                val c = argb[y * width + x]
                val at = (y * w + x) * 4
                bytes[at] = (c shr 16).toByte()
                bytes[at + 1] = (c shr 8).toByte()
                bytes[at + 2] = c.toByte()
                bytes[at + 3] = (c ushr 24).toByte()
            }
            sink.output.write(bytes)
        }
        return sink.finish()
    } finally {
        sink.close()
        log.delete()
    }
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
fun <T> withAutoReleasePool(block: () -> T): T = kotlinx.cinterop.autoreleasepool { block() }
