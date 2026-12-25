package app.absentmotion.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

internal data class CutoutTile(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

internal object CutoutTiles {
    fun plan(width: Int, height: Int, tileSize: Int, overlap: Int): List<CutoutTile> {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(tileSize > 0) { "tileSize must be positive" }
        val safeOverlap = overlap.coerceIn(0, (tileSize - 1).coerceAtLeast(0))
        if (width <= tileSize && height <= tileSize) {
            return listOf(CutoutTile(0, 0, width, height))
        }
        val xs = axisStarts(width, tileSize, safeOverlap)
        val ys = axisStarts(height, tileSize, safeOverlap)
        val out = ArrayList<CutoutTile>(xs.size * ys.size)
        for (y in ys) {
            val h = min(tileSize, height - y)
            for (x in xs) {
                val w = min(tileSize, width - x)
                out.add(CutoutTile(x, y, w, h))
            }
        }
        return out
    }

    private fun axisStarts(length: Int, tileSize: Int, overlap: Int): List<Int> {
        if (length <= tileSize) return listOf(0)
        val step = max(1, tileSize - overlap)
        val starts = ArrayList<Int>()
        var pos = 0
        while (pos + tileSize < length) {
            starts.add(pos)
            pos += step
        }
        val last = length - tileSize
        if (starts.isEmpty() || starts.last() != last) starts.add(last)
        return starts
    }

    fun blendWeight(localPos: Int, tileSpan: Int, hasStartNeighbor: Boolean, hasEndNeighbor: Boolean, overlap: Int): Float {
        if (overlap <= 0) return 1f
        var w = 1f
        if (hasStartNeighbor && localPos < overlap) {
            val t = (localPos + 0.5f) / overlap
            w = min(w, (0.5 - 0.5 * cos(PI * t.coerceIn(0f, 1f))).toFloat())
        }
        val fromEnd = tileSpan - 1 - localPos
        if (hasEndNeighbor && fromEnd < overlap) {
            val t = (fromEnd + 0.5f) / overlap
            w = min(w, (0.5 - 0.5 * cos(PI * t.coerceIn(0f, 1f))).toFloat())
        }
        return w.coerceIn(0.0001f, 1f)
    }

    fun stitchAlpha(width: Int, height: Int, overlap: Int, tiles: List<Pair<CutoutTile, ByteArray>>): ByteArray {
        val acc = FloatArray(width * height)
        val wsum = FloatArray(width * height)
        for ((tile, alpha) in tiles) {
            val hasLeft = tile.x > 0
            val hasRight = tile.right < width
            val hasTop = tile.y > 0
            val hasBottom = tile.bottom < height
            for (dy in 0 until tile.height) {
                val wy = blendWeight(dy, tile.height, hasTop, hasBottom, overlap)
                val dstRow = (tile.y + dy) * width
                val srcRow = dy * tile.width
                for (dx in 0 until tile.width) {
                    val wx = blendWeight(dx, tile.width, hasLeft, hasRight, overlap)
                    val weight = wx * wy
                    val dst = dstRow + tile.x + dx
                    acc[dst] += (alpha[srcRow + dx].toInt() and 0xFF) * weight
                    wsum[dst] += weight
                }
            }
        }
        return ByteArray(width * height) { i ->
            if (wsum[i] <= 0f) 0 else (acc[i] / wsum[i] + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }
}
