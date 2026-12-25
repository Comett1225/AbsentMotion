package app.absentmotion.audio

import android.content.Context
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.effects

internal fun sceneHasAudioSpectrum(scene: Scene): Boolean {
    fun has(layers: List<Layer>): Boolean = layers.any { layer ->
        layer.effects.any { it["hidden"] != "true" && it["id"] == "absent.audiospectrum" } ||
            (layer.nested?.layers?.let(::has) == true)
    }
    return has(scene.layers)
}

internal fun spectrumAudioUris(scene: Scene): Set<String> {
    if (!sceneHasAudioSpectrum(scene)) return emptySet()
    return AudioClip.of(scene, wait = false).mapTo(LinkedHashSet()) { it.uri }
}

internal fun decodeMonoPcm(source: PcmSource, maxSeconds: Int = 600): Pair<Int, FloatArray>? {
    val first = source.next() ?: return null
    val srcRate = first.rate.coerceAtLeast(1)
    val step = maxOf(1, srcRate / 32000)
    val outRate = maxOf(1, srcRate / step)
    val cap = (outRate.toLong() * maxSeconds.coerceAtLeast(1)).coerceAtMost(24_000_000L).toInt()
    val est = if (source.durationUs > 0) ((source.durationUs * outRate / 1_000_000L) + 1024L).coerceIn(1024L, cap.toLong()).toInt() else 32768
    var buf = FloatArray(est)
    var count = 0
    var phase = 0

    fun pushChunk(c: PcmChunk) {
        val frames = c.frames.coerceAtMost(c.pcm.size / 2)
        for (i in 0 until frames) {
            if (phase == 0) {
                if (count >= cap) return
                if (count >= buf.size) buf = buf.copyOf(minOf(cap, maxOf(buf.size * 2, count + 4096)))
                val l = c.pcm[2 * i].toFloat()
                val r = c.pcm[2 * i + 1].toFloat()
                buf[count++] = (l + r) * (0.5f / 32768.0f)
            }
            phase = (phase + 1) % step
        }
    }

    pushChunk(first)
    while (count < cap) {
        val next = source.next() ?: break
        pushChunk(next)
    }
    if (count == 0) return null
    return outRate to buf.copyOf(count)
}

internal fun decodeMonoPcm(context: Context, uri: String, maxSeconds: Int = 600): Pair<Int, FloatArray>? =
    runCatching { PcmDecoder(context, uri).use { decodeMonoPcm(it, maxSeconds) } }.getOrNull()
