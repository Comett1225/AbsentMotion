package app.absentmotion.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.model.Scene
import app.absentmotion.model.StrokePoint
import app.absentmotion.model.XmlNode
import app.absentmotion.platform.Matrix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

class EdgePicture(val width: Int, val height: Int, val pixels: ByteArray, val scale: Float)

internal const val SMART_TOLERANCE = 0.1f
private const val EDGE_SIDE = 1024f

internal class SmartRegion(private val picture: EdgePicture, tolerance: Float = SMART_TOLERANCE) {
    private val w = picture.width
    private val h = picture.height
    private val px = picture.pixels
    private val inside = BooleanArray(w * h)
    private val seen = IntArray(w * h)
    private var serial = 0
    private var queue = IntArray(256)
    private val limit = (tolerance * 255) * (tolerance * 255)
    private var minX = Int.MAX_VALUE
    private var minY = Int.MAX_VALUE
    private var maxX = -1
    private var maxY = -1

    operator fun contains(at: Pair<Int, Int>): Boolean = at.first in 0 until w && at.second in 0 until h && inside[at.second * w + at.first]

    private fun c(i: Int, k: Int) = px[i * 4 + k].toInt() and 255

    fun dab(cx: Float, cy: Float, radius: Float) {
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        if (cx < 0 || cy < 0 || x0 >= w || y0 >= h) return
        val r2 = radius.coerceAtLeast(0.75f).let { it * it }
        val seed = y0 * w + x0
        val luma = c(seed, 0) + 2 * c(seed, 1) + c(seed, 2)
        val warm = c(seed, 0) - c(seed, 1)
        val cool = c(seed, 2) - c(seed, 1)
        val alpha = c(seed, 3)
        fun near(i: Int): Boolean {
            val dl = (c(i, 0) + 2 * c(i, 1) + c(i, 2) - luma) / 4f
            val dw = (c(i, 0) - c(i, 1) - warm) / 2f
            val dc = (c(i, 2) - c(i, 1) - cool) / 2f
            val da = (c(i, 3) - alpha).toFloat()
            return dl * dl + dw * dw + dc * dc + da * da <= limit
        }
        fun mark(i: Int) {
            inside[i] = true
            val x = i % w
            val y = i / w
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        serial++
        var head = 0
        var tail = 0
        queue[tail++] = seed
        seen[seed] = serial
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            mark(i)
            for (step in 0 until 4) {
                val nx = x + if (step == 0) 1 else if (step == 1) -1 else 0
                val ny = y + if (step == 2) 1 else if (step == 3) -1 else 0
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val j = ny * w + nx
                if (seen[j] == serial) continue
                seen[j] = serial
                val dx = nx + 0.5f - cx
                val dy = ny + 0.5f - cy
                if (dx * dx + dy * dy > r2) continue
                if (!near(j)) { mark(j); continue }
                if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
                queue[tail++] = j
            }
        }
    }

    fun outlines(tolerance: Float = 0.7f): List<FloatArray> {
        if (maxX < 0) return emptyList()
        val bx = minX - 1
        val by = minY - 1
        val bw = maxX - minX + 3
        val bh = maxY - minY + 3
        val solid = BooleanArray(bw * bh) { k -> val x = bx + k % bw; val y = by + k / bw; x in 0 until w && y in 0 until h && inside[y * w + x] }
        val outside = BooleanArray(bw * bh)
        val open = IntArray(bw * bh)
        var tail = 0
        open[tail++] = 0
        outside[0] = true
        var head = 0
        while (head < tail) {
            val k = open[head++]
            val x = k % bw
            val y = k / bw
            for (step in 0 until 4) {
                val nx = x + if (step == 0) 1 else if (step == 1) -1 else 0
                val ny = y + if (step == 2) 1 else if (step == 3) -1 else 0
                if (nx < 0 || ny < 0 || nx >= bw || ny >= bh) continue
                val j = ny * bw + nx
                if (outside[j] || solid[j]) continue
                outside[j] = true
                open[tail++] = j
            }
        }
        for (k in solid.indices) if (!outside[k]) solid[k] = true
        val gw = bw + 1
        val out = IntArray(gw * (bh + 1))
        fun filled(x: Int, y: Int) = x in 0 until bw && y in 0 until bh && solid[y * bw + x]
        for (y in 0 until bh) for (x in 0 until bw) {
            if (!solid[y * bw + x]) continue
            if (!filled(x, y - 1)) out[y * gw + x] = out[y * gw + x] or 1
            if (!filled(x + 1, y)) out[y * gw + x + 1] = out[y * gw + x + 1] or 2
            if (!filled(x, y + 1)) out[(y + 1) * gw + x + 1] = out[(y + 1) * gw + x + 1] or 4
            if (!filled(x - 1, y)) out[(y + 1) * gw + x] = out[(y + 1) * gw + x] or 8
        }
        val loops = ArrayList<FloatArray>()
        for (start in out.indices) {
            if (out[start] == 0) continue
            val corners = ArrayList<Float>()
            var at = start
            var dir = Integer.numberOfTrailingZeros(out[start])
            var last = -1
            do {
                if (dir != last) { corners += (bx + at % gw).toFloat(); corners += (by + at / gw).toFloat(); last = dir }
                out[at] = out[at] and (1 shl dir).inv()
                at += when (dir) { 0 -> 1; 1 -> gw; 2 -> -1; else -> -gw }
                val bits = out[at]
                dir = intArrayOf((dir + 1) % 4, dir, (dir + 3) % 4).firstOrNull { bits and (1 shl it) != 0 } ?: break
            } while (at != start)
            val loop = simplified(corners.toFloatArray(), tolerance)
            if (loop.size >= 6 && abs(area(loop)) >= 1f) loops += loop
        }
        return loops
    }
}

private fun area(p: FloatArray): Float {
    var sum = 0f
    val n = p.size / 2
    for (i in 0 until n) { val j = (i + 1) % n; sum += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1] }
    return sum / 2
}

private fun simplified(p: FloatArray, tolerance: Float): FloatArray {
    val n = p.size / 2
    if (n < 4) return p
    var far = 0
    var best = -1f
    for (i in 1 until n) { val d = hypot(p[2 * i] - p[0], p[2 * i + 1] - p[1]); if (d > best) { best = d; far = i } }
    val keep = BooleanArray(n)
    keep[0] = true
    keep[far] = true
    fun reduce(a: Int, b: Int) {
        val stack = ArrayDeque<Pair<Int, Int>>().apply { add(a to b) }
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            val end = e % n
            val ax = p[2 * s]; val ay = p[2 * s + 1]; val ex = p[2 * end]; val ey = p[2 * end + 1]
            val len = hypot(ex - ax, ey - ay)
            var worst = -1f
            var at = -1
            for (k in s + 1 until e) {
                val i = k % n
                val d = if (len < 1e-6f) hypot(p[2 * i] - ax, p[2 * i + 1] - ay) else abs((ex - ax) * (ay - p[2 * i + 1]) - (ax - p[2 * i]) * (ey - ay)) / len
                if (d > worst) { worst = d; at = k }
            }
            if (at >= 0 && worst > tolerance) { keep[at % n] = true; stack.add(s to at); stack.add(at to e) }
        }
    }
    reduce(0, far)
    reduce(far, n)
    return (0 until n).filter { keep[it] }.flatMap { listOf(p[2 * it], p[2 * it + 1]) }.toFloatArray()
}

internal class SmartStroke(
    scope: CoroutineScope, picture: Deferred<EdgePicture?>, toScene: Matrix, sceneRadius: Float,
    val restore: Boolean, val toScreen: Matrix, val shown: Int, val width: Float, val hardness: Float,
) {
    private val points = Channel<FloatArray>(Channel.UNLIMITED)
    var outline by mutableStateOf<List<List<StrokePoint>>>(emptyList())
        private set
    val raw = ArrayList<StrokePoint>()
    private var added by mutableIntStateOf(0)
    val trail: List<StrokePoint> get() = raw.also { added }

    private val result = scope.async(Dispatchers.Default) {
        val pic = picture.await() ?: return@async null
        val region = SmartRegion(pic)
        val toPicture = Matrix().apply { set(toScene); postScale(pic.scale, pic.scale) }
        val back = Matrix().also { toPicture.invert(it) }
        val radius = sceneRadius * pic.scale
        val step = (radius / 4).coerceAtLeast(1f)
        fun local(loops: List<FloatArray>) = loops.map { loop -> loop.copyOf().also(back::mapPoints).toList().chunked(2) { StrokePoint(it[0], it[1], 1f) } }
        var previous: FloatArray? = null
        fun paint(raw: FloatArray) {
            val at = raw.copyOf().also(toPicture::mapPoints)
            val from = previous ?: at
            val pieces = ceil(hypot(at[0] - from[0], at[1] - from[1]) / step).toInt().coerceIn(1, 10_000)
            for (k in (if (previous == null) 0 else 1)..pieces) region.dab(from[0] + (at[0] - from[0]) * k / pieces, from[1] + (at[1] - from[1]) * k / pieces, radius)
            previous = at
        }
        for (raw in points) {
            paint(raw)
            while (true) paint(points.tryReceive().getOrNull() ?: break)
            outline = local(region.outlines())
        }
        local(region.outlines()).also { outline = it }
    }

    fun add(x: Float, y: Float) {
        raw += StrokePoint(x, y, 1f)
        added++
        points.trySend(floatArrayOf(x, y))
    }

    suspend fun finish(): List<List<StrokePoint>>? {
        points.close()
        return try { result.await() } catch (e: kotlinx.coroutines.CancellationException) { currentCoroutineContext().ensureActive(); null }
    }
}

internal fun XmlNode.aloneWith(id: Long): XmlNode = copy(attrs = attrs + ("bgcolor" to "#00000000"), children = children.map { it.keptFor(id) })

private fun XmlNode.keptFor(id: Long): XmlNode = when {
    name !in Scene.LAYER_TAGS || name == "camera" || name == "light" -> this
    this["id"]?.toLongOrNull() == id -> copy(attrs = attrs - "hidden" - "clippingMask", children = children.filter { it.name != "brushMask" })
    holdsLayer(id) -> copy(children = children.filter { it.name != "brushMask" }.map { child -> if (child.name == "scene") child.copy(children = child.children.map { it.keptFor(id) }) else child })
    else -> copy(attrs = attrs + ("hidden" to "true"))
}

internal suspend fun EditorState.edgePicture(layerId: Long, timeMs: Int): EdgePicture? {
    val shown = scene
    val long = maxOf(shown.width, shown.height).coerceAtLeast(1)
    val k = minOf(1f, EDGE_SIDE / long)
    val w = (shown.width * k).roundToInt().coerceAtLeast(1)
    val h = (shown.height * k).roundToInt().coerceAtLeast(1)
    val xml = Scene(shown.node.aloneWith(layerId)).toXml()
    val pixels = runCatching { engine.exportSession(xml) { still(timeMs, w, h) } }.getOrNull() ?: return null
    return EdgePicture(w, h, pixels, w.toFloat() / shown.width.coerceAtLeast(1))
}
