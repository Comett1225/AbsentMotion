package app.absentmotion.editor

import android.app.ActivityManager
import app.absentmotion.globalState
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.rawFrameImage
import app.absentmotion.platform.releaseFrameImage
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Smoothing
import app.absentmotion.model.Scene
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

private const val MIB = 1L shl 20
private const val MAX_BUDGET = 256 * MIB
private const val MAX_DISK_BUDGET = 1024 * MIB
private const val DISK_RESERVE = 1024 * MIB
private const val CACHE_PREFIX = "preview-cache-"
private const val MAX_SIDE = 1920
private const val ESTIMATE_PER_MILLE = 150L
private const val QUALITY = 85
private const val AHEAD = 2
private const val POOL = AHEAD + 3
private const val TAG = "AMCache"

fun previewCacheBudget(memoryClassMb: Int, lowRam: Boolean, compatible: Boolean): Long {
    val percent = when { lowRam -> 8; compatible -> 12; else -> 15 }
    return minOf(MAX_BUDGET, memoryClassMb.coerceAtLeast(16) * MIB * percent / 100)
}

const val LOW_RAM_BYTES = 8704 * MIB

fun rawStoreBudget(heapMax: Long, physical: Long): Long =
    minOf(4096 * MIB, heapMax * 2 / 5, if (physical > 0) physical / (if (physical <= LOW_RAM_BYTES) 16 else 8) else Long.MAX_VALUE)

fun storeBudget(budget: Long, width: Int, height: Int): Long = maxOf(budget / 4, budget - POOL * 4L * width * height)

fun cacheFrameSize(sceneWidth: Int, sceneHeight: Int, fit: Float, divisor: Int): Pair<Int, Int> {
    val longest = maxOf(sceneWidth, sceneHeight, 1)
    val cap = minOf(1f, MAX_SIDE.toFloat() / longest)
    val scale = if (fit > 0f) minOf(fit / divisor.coerceAtLeast(1), cap) else cap / divisor.coerceAtLeast(1)
    return maxOf(1, (sceneWidth * scale).roundToInt()) to maxOf(1, (sceneHeight * scale).roundToInt())
}

fun framesThatFit(budget: Long, width: Int, height: Int): Int =
    (budget / maxOf(1L, width.toLong() * height * ESTIMATE_PER_MILLE / 1000)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

fun renderRange(lastFrame: Int, playhead: Int, maxFrames: Int): IntRange {
    val total = lastFrame.coerceAtLeast(0) + 1
    if (maxFrames >= total) return 0 until total
    val count = maxFrames.coerceAtLeast(1)
    val start = playhead.coerceIn(0, total - count)
    return start until start + count
}

fun previewRange(lastFrame: Int, playhead: Int, budget: Long, width: Int, height: Int): IntRange =
    renderRange(lastFrame, playhead, framesThatFit(budget, width, height))

fun flattenOnChecker(rgba: ByteArray, width: Int, height: Int, cell: Float): Boolean {
    val size = cell.coerceAtLeast(1f)
    var translucent = false
    var i = 3
    for (y in 0 until height) {
        val row = ((height - y - 0.5f) / size).toInt()
        for (x in 0 until width) {
            val a = rgba[i].toInt() and 0xff
            if (a != 0xff) {
                translucent = true
                val base = if ((((x + 0.5f) / size).toInt() + row) and 1 == 1) 0xcc else 0xe5
                for (c in 1..3) rgba[i - c] = (((rgba[i - c].toInt() and 0xff) * a + base * (255 - a) + 127) / 255).toByte()
                rgba[i] = -1
            }
            i += 4
        }
    }
    return translucent
}

class FrameStore(val first: Int, val budget: Long, private val file: java.io.File? = null, val raw: Boolean = false) : java.io.Closeable {
    private data class Record(val data: ByteArray?, val offset: Long, val size: Int)
    private val records = java.util.TreeMap<Int, Record>()
    private val disk = file?.let { java.io.RandomAccessFile(it, "rw").apply { setLength(0) } }
    private val io = Any()
    private var end = 0L
    private var closed = false
    @Volatile var bytes = 0L
        private set
    @Volatile var count = 0
        private set
    val last: Int get() = synchronized(this) { records.lastKeyOrNull() ?: first - 1 }
    val onDisk: Boolean get() = disk != null

    @Synchronized fun add(frame: ByteArray): Boolean = put(first + count, frame)

    @Synchronized fun put(index: Int, frame: ByteArray): Boolean {
        if (closed || index < first || bytes - (records[index]?.size ?: 0) + frame.size > budget) return false
        val target = disk
        val offset = end
        if (target != null) {
            try { synchronized(io) { target.seek(offset); target.write(frame) } }
            catch (_: java.io.IOException) { return false }
            end += frame.size
        }
        bytes -= records[index]?.size ?: 0
        records[index] = Record(if (target == null) frame else null, offset, frame.size)
        bytes += frame.size
        count = records.size
        return true
    }

    @Synchronized fun removeWhere(remove: (Int) -> Boolean) {
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next()
            if (remove(record.key)) { bytes -= record.value.size; iterator.remove() }
        }
        count = records.size
    }

    @Synchronized fun evictFarther(at: Int, frame: Int): Boolean {
        if (records.isEmpty()) return false
        val victim = farthest(at) ?: return false
        if (distance(victim, at) <= distance(frame, at)) return false
        bytes -= records.remove(victim)!!.size
        count = records.size
        return true
    }

    @Synchronized fun putEvicting(index: Int, frame: ByteArray, at: Int): Boolean {
        if (closed || index < first) return false
        while (bytes - (records[index]?.size ?: 0) + frame.size > budget) {
            val victim = farthest(at) ?: return false
            if (distance(victim, at) <= distance(index, at)) return false
            bytes -= records.remove(victim)!!.size
            count = records.size
        }
        return put(index, frame)
    }

    private fun farthest(at: Int): Int? {
        if (records.isEmpty()) return null
        val first = records.firstKey()
        val last = records.lastKey()
        return if (distance(first, at) >= distance(last, at)) first else last
    }

    private fun distance(frame: Int, at: Int): Long = if (frame >= at) (frame - at).toLong() else 2L * (at - frame)

    @Synchronized fun runs(): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        var end = -2
        for (k in records.keys) {
            if (k != end + 1) { if (start >= 0) out += start..end; start = k }
            end = k
        }
        if (start >= 0) out += start..end
        return out
    }

    @Synchronized operator fun contains(frame: Int): Boolean = !closed && records.containsKey(frame)

    operator fun get(frame: Int): ByteArray? {
        val record = synchronized(this) {
            if (closed) return null
            records[frame] ?: return null
        }
        record.data?.let { return it }
        val out = ByteArray(record.size)
        return try {
            synchronized(io) {
                val buffer = ByteBuffer.wrap(out)
                var at = record.offset
                val channel = disk!!.channel
                while (buffer.hasRemaining()) {
                    val read = channel.read(buffer, at)
                    if (read <= 0) return null
                    at += read
                }
            }
            out
        } catch (_: java.io.IOException) { null }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        synchronized(io) { runCatching { disk?.close() } }
        records.clear()
        bytes = 0L
        count = 0
        file?.delete()
    }

    private fun <K, V> java.util.TreeMap<K, V>.lastKeyOrNull(): K? = if (isEmpty()) null else lastKey()
}

fun diskBudget(free: Long): Long = minOf(MAX_DISK_BUDGET, (free - DISK_RESERVE) / 4).coerceAtLeast(0L)

data class CacheKey(val projectId: String, val scene: Scene, val divisor: Int, val androidEmoji: Boolean, val resources: Long = 0, val accurateBlur: Boolean = true, val group: List<Long> = emptyList(), val proxies: Boolean = true)

internal fun cacheBarShows(cached: CacheKey, now: CacheKey, catchingUp: Boolean): Boolean =
    cached.projectId == now.projectId && (cached.scene.node === now.scene.node || catchingUp && cached.copy(scene = now.scene) == now)

class FramePlayer internal constructor(private val store: FrameStore, val width: Int, val height: Int) {
    class Shown(val frame: Int, val image: ImageBitmap, val at: Long)
    private class Decoded(val bitmap: Bitmap?, val image: ImageBitmap)

    var shown by mutableStateOf<Shown?>(null)
        private set
    @Volatile var shows = 0L
        private set
    private val thread = HandlerThread("am-cache-decode").apply { start() }
    private val handler = Handler(thread.looper)
    private val decoded = HashMap<Int, Decoded>()
    private val stale = ArrayList<Decoded>()
    private val recent = ArrayDeque<Int>()
    @Volatile private var wanted = -1
    @Volatile private var ahead = false
    @Volatile private var closed = false
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val work = Runnable { decodeWanted() }

    fun want(frame: Int, playing: Boolean) {
        if (closed) return
        val version = epoch.get()
        wanted = frame
        ahead = playing
        val ready = synchronized(this) { decoded[frame] }
        if (ready != null) show(frame, ready.image, version)
        val aheadMissing = playing && synchronized(this) { (1..AHEAD).any { frame + it !in decoded } }
        if (ready == null || aheadMissing) {
            handler.removeCallbacks(work)
            handler.post(work)
        }
    }

    private fun show(frame: Int, image: ImageBitmap, version: Long) {
        synchronized(this) {
            if (closed || epoch.get() != version) return
            if (recent.lastOrNull() != frame) { recent.addLast(frame); shows++ }
            while (recent.size > 2) recent.removeFirst()
            shown = Shown(frame, image, System.nanoTime())
        }
    }

    private fun decodeWanted() {
        val version = epoch.get()
        val target = wanted
        if (target < 0 || closed) return
        decode(target, version)?.let { if (wanted == target || ahead && target <= wanted && (shown?.frame ?: -1) !in target..wanted) show(target, it.image, version) }
        if (!ahead) return
        for (k in 1..AHEAD) {
            if (wanted != target || closed || epoch.get() != version) return
            decode(target + k, version)
        }
    }

    private fun decode(frame: Int, version: Long): Decoded? {
        synchronized(this) { decoded[frame] }?.let { return it }
        if (!current(frame, version)) return null
        val bytes = store[frame] ?: return null
        if (!current(frame, version)) return null
        val reuse = synchronized(this) { victim() }
        val made = if (store.raw) {
            Decoded(null, (try { rawFrameImage(bytes, width, height) } catch (_: OutOfMemoryError) { null }) ?: return null)
        } else {
            val bitmap = decodeEncoded(bytes, reuse) ?: return null
            Decoded(bitmap, bitmap.asImageBitmap())
        }
        synchronized(this) {
            if (closed || version != epoch.get()) {
                if (!store.raw) made.bitmap?.recycle() else releaseFrameImage(made.image)
                return null
            }
            decoded[frame] = made
        }
        return made
    }

    private fun current(frame: Int, version: Long): Boolean {
        if (closed || version != epoch.get()) return false
        val now = wanted
        return frame == now || (ahead && frame in now..now + AHEAD)
    }

    private fun decodeEncoded(bytes: ByteArray, reuse: Bitmap?): Bitmap? {
        val options = BitmapFactory.Options().apply { inMutable = true; inBitmap = reuse }
        val bitmap = try {
            try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
            catch (_: IllegalArgumentException) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
            }
        } catch (_: OutOfMemoryError) { null }
        return bitmap
    }

    private fun victim(): Bitmap? {
        if (decoded.size < POOL) return null
        val target = wanted
        val frame = decoded.keys.filter { it !in recent && it !in target..target + AHEAD }.maxByOrNull { abs(it - target) } ?: return null
        val removed = decoded.remove(frame) ?: return null
        if (store.raw) releaseFrameImage(removed.image)
        return removed.bitmap
    }

    internal fun drop() {
        epoch.incrementAndGet()
        val gone = synchronized(this) {
            val previous = decoded.values.toList()
            decoded.clear()
            recent.clear()
            if (!store.raw) {
                stale += previous
                while (stale.size > 6) stale.removeAt(0).bitmap?.recycle()
            }
            previous
        }
        shown = null
        if (store.raw) gone.forEach { releaseFrameImage(it.image) }
    }

    internal fun close() {
        closed = true
        handler.removeCallbacks(work)
        thread.quitSafely()
        drop()
        synchronized(this) {
            stale.forEach { it.bitmap?.recycle() }
            stale.clear()
        }
    }
}

object PreviewCache {
    enum class Phase { Empty, Rendering, Ready }
    enum class PreRender { None, Rendering, Ready, Outdated }
    private enum class Outcome { Done, Full, Stopped, Failed, NoMemory }

    var phase by globalState { mutableStateOf(Phase.Empty) }
        private set
    var progress by globalState { mutableFloatStateOf(0f) }
        private set
    var key by globalState { mutableStateOf<CacheKey?>(null) }
        private set
    var player by globalState { mutableStateOf<FramePlayer?>(null) }
        private set
    private var rendered by globalState { mutableStateOf<CacheKey?>(null) }
    var paused by globalState { mutableStateOf(false) }
        private set
    private var resumable = false
    private var storeSize = 0 to 0
    @Volatile private var store: FrameStore? = null
    @Volatile private var stopRequested = false
    @Volatile private var memoryStopped = false
    @Volatile private var building: FrameStore? = null
    private var job: Job? = null
    private var generation = 0
    var revision by globalState { mutableLongStateOf(0L) }
        private set
    private var revisedNs = 0L
    private fun revise(force: Boolean = false) {
        val now = System.nanoTime()
        if (force || now - revisedNs > 100_000_000L) { revisedNs = now; revision++ }
    }
    fun runs(): List<IntRange> = if (!paused && (automatic || phase == Phase.Ready)) store?.runs().orEmpty() else emptyList()
    fun runsFor(state: EditorState): List<IntRange> =
        if (key?.let { cacheBarShows(it, keyOf(state), automatic && phase != Phase.Rendering) } == true) runs() else emptyList()
    var fit by globalState { mutableFloatStateOf(0f) }
    var checkerCell by globalState { mutableFloatStateOf(25f) }
    var automatic = false
        private set
    private var preparedCell = 0f
    private var slowUntilNs = 0L
    @Volatile private var interactionNs = 0L
    fun interaction() { interactionNs = System.nanoTime() }
    val idleMs: Long get() = if (PlatformFeatures.desktop) 1_000L else 2_000L
    fun idle(): Boolean = System.nanoTime() - interactionNs >= idleMs * 1_000_000L

    suspend fun follow(next: CacheKey) {
        val previous = key ?: return
        if (!automatic || phase == Phase.Rendering || previous.scene == next.scene || previous.copy(scene = next.scene) != next) return
        val dirty = withContext(Dispatchers.Default) { previewDirtyRanges(previous.scene, next.scene) }
        currentCoroutineContext().ensureActive()
        if (key !== previous) return
        store?.removeWhere { frame -> dirty.any { frame in it } || frame > next.scene.lastFrame }
        if (dirty.isNotEmpty()) player?.drop()
        key = next
        revise(force = true)
    }

    suspend fun prepare(state: EditorState, context: Context, accept: () -> Boolean) {
        if (!accept() || phase == Phase.Rendering || fit <= 0f || !state.settings.backgroundPreview) return
        val next = keyOf(state)
        val at = state.frame
        val cell = checkerCell
        val (width, height) = cacheFrameSize(next.scene.width, next.scene.height, fit, next.divisor)
        val previous = key
        if (!automatic || previous == null || previous.copy(scene = next.scene) != next || player?.width != width || player?.height != height || preparedCell != cell) {
            if (!automatic && previous == next && phase == Phase.Ready) return
            clear()
            val manager = context.applicationContext.getSystemService(ActivityManager::class.java)
            val raw = PlatformFeatures.desktop
            val budget = if (raw) rawStoreBudget(Runtime.getRuntime().maxMemory(), ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }.totalMem)
                else storeBudget(previewCacheBudget(manager?.memoryClass ?: 128, manager?.isLowRamDevice == true, Tier.compatible), width, height)
            store = FrameStore(0, budget, raw = raw)
            player = FramePlayer(store!!, width, height)
            automatic = true
            preparedCell = cell
        } else follow(next)
        key = next
        phase = Phase.Ready
        val mine = generation
        fun current() = generation == mine && accept() && key == next && state.engine.mediaRevision.value == next.resources
        if (!current() || System.nanoTime() < slowUntilNs) return
        val built = store ?: return
        val encoder = if (built.raw) null else try { Encoder(width, height) } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
            return
        }
        try {
            val order = previewOrder(next.scene.lastFrame, at, if (built.raw) 30 else 1)
            var index = 0
            var refused = 0
            while (index < order.size) {
                val frame = order[index]
                currentCoroutineContext().ensureActive()
                if (!current()) return
                if (frame in built) { index++; continue }
                if (!heapRoom(width.toLong() * height * 12)) return
                val started = System.nanoTime()
                val pixels = state.engine.capturePreviewFrame(next.scene, next.scene.frameStart(frame), width, height, next.accurateBlur, ::current)
                if (pixels == null) {
                    if (!built.raw || ++refused >= 20) { refused = 0; index++; continue }
                    delay(50)
                    continue
                }
                refused = 0
                index++
                currentCoroutineContext().ensureActive()
                if (!current()) return
                val stored = withContext(Dispatchers.Default) { if (encoder == null) pixels.also { flattenOnChecker(it, width, height, cell) } else encoder.encode(pixels, cell) } ?: return
                if (!current()) return
                if (!built.putEvicting(frame, stored, at)) { revise(force = true); return }
                revise()
                val elapsed = System.nanoTime() - started
                if (elapsed > 80_000_000L) {
                    slowUntilNs = System.nanoTime() + 10_000_000_000L
                    if (!built.raw) return
                    delay(10_000L)
                    continue
                }
                delay(maxOf(30L, elapsed / 1_000_000))
            }
            revise(force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
        } catch (e: Exception) {
            Log.w(TAG, "automatic preview preparation failed", e)
            slowUntilNs = System.nanoTime() + 10_000_000_000L
        } finally { encoder?.bitmap?.recycle() }
    }

    val first: Int get() = store?.first ?: 0
    val last: Int get() = store?.last ?: -1

    fun covers(frame: Int): Boolean = store?.contains(frame) == true

    fun preRender(state: EditorState, resources: Long = state.engine.mediaRevision.value): PreRender = when {
        phase == Phase.Rendering -> PreRender.Rendering
        paused -> PreRender.None
        phase == Phase.Ready && !automatic && key == keyOf(state, resources) -> PreRender.Ready
        rendered?.projectId == state.projectId -> PreRender.Outdated
        else -> PreRender.None
    }

    fun keyOf(state: EditorState, resources: Long = state.engine.mediaRevision.value) =
        CacheKey(state.projectId, state.scene, state.settings.previewQuality.divisor, state.settings.androidEmoji, resources, state.settings.fullMotionBlur, state.groupPath, state.settings.useProxies)

    fun render(state: EditorState, context: Context, scope: CoroutineScope) {
        if (phase == Phase.Rendering) return
        val app = context.applicationContext
        val scene = state.scene
        val divisor = state.settings.previewQuality.divisor
        val (width, height) = cacheFrameSize(scene.width, scene.height, fit, divisor)
        val manager = app.getSystemService(ActivityManager::class.java)
        val memory = storeBudget(previewCacheBudget(manager?.memoryClass ?: 128, manager?.isLowRamDevice == true, Tier.compatible), width, height)
        val folder = app.cacheDir
        val onDisk = runCatching { diskBudget(folder.usableSpace) }.getOrDefault(0L)
        val budget = maxOf(memory, onDisk)
        val expected = previewRange(scene.lastFrame, state.frame, budget, width, height)
        val range = expected.first..maxOf(scene.lastFrame, 0)
        val next = keyOf(state)
        val cell = checkerCell
        val kept = store?.takeIf { paused && !automatic && phase == Phase.Ready && key == next && storeSize == width to height }
        if (kept != null && (!resumable || kept.last >= scene.lastFrame)) {
            paused = false
            rendered = next
            revise(force = true)
            toast(app, rangeLabel(app, scene.fps))
            return
        }
        if (kept == null) clear() else {
            paused = false
            stopRequested = false
            memoryStopped = false
            player?.close()
            player = null
            progress = (kept.count.toFloat() / (range.last - kept.first + 1).coerceAtLeast(1)).coerceAtMost(0.99f)
        }
        state.playing = false
        val mine = generation
        phase = Phase.Rendering
        job = scope.launch {
            var made: FrameStore? = null
            try {
                val started = System.nanoTime()
                val built = kept ?: withContext(Dispatchers.IO) {
                    folder.listFiles { f -> f.name.startsWith(CACHE_PREFIX) }?.forEach { it.delete() }
                    if (onDisk > memory) runCatching { FrameStore(range.first, budget, java.io.File(folder, CACHE_PREFIX + System.nanoTime() + ".bin")) }.getOrNull() else null
                } ?: FrameStore(range.first, memory)
                made = built
                building = built
                var resources = next.resources
                val outcome = try {
                    withContext(Dispatchers.Default) { renderFrames(state.engine, scene, if (kept == null) range else kept.last + 1..range.last, expected.count(), (range.last - built.first + 1).coerceAtLeast(1), width, height, cell, next.accurateBlur, built) { resources = it } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    Outcome.NoMemory
                } catch (e: Exception) {
                    Log.w(TAG, "preview render failed", e)
                    Outcome.Failed
                }
                if (mine != generation) return@launch
                val ms = (System.nanoTime() - started) / 1e6
                val per = built.count.coerceAtLeast(1)
                Log.i(TAG, "render %s frames=%d of %d size=%dx%d bytes=%d avg=%d budget=%d ms=%.0f perFrame=%.1f still=%.1f encode=%.1f".format(
                    outcome, built.count, range.count(), width, height, built.bytes, built.bytes / per, budget, ms, ms / per, stillNs / 1e6 / per, encodeNs / 1e6 / per))
                finish(app, next.copy(resources = resources), built, width, height, outcome, scene.lastFrame, scene.fps)
            } finally {
                if (building === made) building = null
            made?.let { if (store !== it) it.close() }
                if (mine == generation && phase == Phase.Rendering) phase = Phase.Empty
            }
        }
    }

    private class Encoder(private val width: Int, private val height: Int) {
        val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val out = ByteArrayOutputStream(width * height / 4)

        fun encode(pixels: ByteArray, cell: Float, lossless: Boolean = false): ByteArray? {
            flattenOnChecker(pixels, width, height, cell)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            out.reset()
            return if (bitmap.compress(if (lossless) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, QUALITY, out)) out.toByteArray() else null
        }
    }

    @Volatile private var stillNs = 0L
    @Volatile private var encodeNs = 0L

    private suspend fun renderFrames(engine: EngineThread, scene: Scene, range: IntRange, expected: Int, total: Int, width: Int, height: Int, cell: Float, accurateBlur: Boolean, built: FrameStore,
                                     ready: (Long) -> Unit): Outcome =
        engine.exportSession(scene, Smoothing(), scene.fps) {
            ready(engine.mediaRevision.value)
            stillNs = 0L
            encodeNs = 0L
            val encoders = arrayOf(Encoder(width, height), Encoder(width, height))
            try {
                coroutineScope {
                    var pending: Deferred<ByteArray?>? = null
                    suspend fun keep(): Outcome? {
                        val previous = pending ?: return null
                        pending = null
                        val bytes = previous.await() ?: return Outcome.Failed
                        if (!built.add(bytes)) return Outcome.Full
                        val fit = if (built.bytes > 0) (built.budget.toDouble() * built.count / built.bytes).toInt() else expected
                        progress = (built.count.toFloat() / fit.coerceIn(1, total)).coerceAtMost(0.99f)
                        return null
                    }
                    for ((index, frame) in range.withIndex()) {
                        if (stopRequested) return@coroutineScope keep() ?: Outcome.Stopped
                        if (!heapRoom(width.toLong() * height * 12)) return@coroutineScope keep() ?: Outcome.Full
                        val started = System.nanoTime()
                        val pixels = previewStill(scene.frameStart(frame), width, height, accurateBlur)
                        stillNs += System.nanoTime() - started
                        keep()?.let { return@coroutineScope it }
                        if (pixels == null) return@coroutineScope Outcome.Failed
                        val encoder = encoders[index and 1]
                        pending = async(Dispatchers.Default) {
                            val began = System.nanoTime()
                            encoder.encode(pixels, cell).also { encodeNs += System.nanoTime() - began }
                        }
                    }
                    keep() ?: Outcome.Done
                }
            } finally {
                encoders.forEach { it.bitmap.recycle() }
            }
        }

    private fun heapRoom(needed: Long): Boolean {
        val runtime = Runtime.getRuntime()
        return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) > needed + 24 * MIB
    }

    private fun finish(context: Context, next: CacheKey, built: FrameStore, width: Int, height: Int, outcome: Outcome, lastFrame: Int, fps: Int) {
        if (outcome == Outcome.NoMemory) {
            clear()
            toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        if (built.count == 0) {
            phase = Phase.Empty
            if (outcome == Outcome.Failed) toast(context, context.getString(R.string.preview_cache_failed))
            else if (outcome == Outcome.Full) toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        store = built
        key = next
        paused = outcome == Outcome.Stopped && !memoryStopped
        resumable = paused
        rendered = if (paused) null else next
        storeSize = width to height
        player = FramePlayer(built, width, height)
        phase = Phase.Ready
        progress = 1f
        when {
            outcome == Outcome.Failed -> toast(context, context.getString(R.string.preview_cache_failed))
            (outcome != Outcome.Stopped || memoryStopped) && (built.first > 0 || built.last < lastFrame) ->
                toast(context, context.getString(R.string.preview_cache_partial, timecode(built.first, fps), timecode(built.last + 1, fps)))
        }
    }

    fun rangeLabel(context: Context, fps: Int): String =
        context.getString(R.string.preview_cache_ready_range, timecode(first, fps), timecode(last + 1, fps))

    private fun timecode(frame: Int, fps: Int): String = app.absentmotion.ui.editor.TimelineMath.timecode(frame, fps)

    fun cancel() {
        if (phase == Phase.Rendering) stopRequested = true
    }

    fun pause() {
        if (phase != Phase.Ready || automatic) return
        paused = true
        rendered = null
        revise(force = true)
    }

    fun forget() {
        if (automatic) rendered = null else remove()
    }

    fun remove() {
        clear()
        rendered = null
    }

    fun clear() {
        generation++
        stopRequested = false
        memoryStopped = false
        job?.cancel()
        job = null
        store?.close()
        store = null
        key = null
        paused = false
        resumable = false
        player?.close()
        player = null
        phase = Phase.Empty
        progress = 0f
        automatic = false
        slowUntilNs = 0L
        revise(force = true)
    }

    fun trim(level: Int) {
        if (level == RUNNING_LOW || level == RUNNING_CRITICAL) {
            if (phase == Phase.Rendering && building?.onDisk != true) {
                memoryStopped = true
                cancel()
                Log.i(TAG, "rendering stopped early at trim level $level")
            }
            return
        }
        if (level < BACKGROUND) {
            if (level >= UI_HIDDEN) player?.drop()
            return
        }
        if (phase == Phase.Empty) return
        remove()
        Log.i(TAG, "cache freed at trim level $level")
    }

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private const val RUNNING_LOW = 10
    private const val RUNNING_CRITICAL = 15
    private const val UI_HIDDEN = 20
    private const val BACKGROUND = 40
}
