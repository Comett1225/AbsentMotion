package app.absentmotion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class BeatsTest {
    private val rate = 16000
    private val frameMs = 1000.0 / 30

    private fun track(seconds: Int, firstBeatMs: Double, seed: Long, hz: Double, decayMs: Double): Pair<FloatArray, List<Double>> {
        val pcm = FloatArray(seconds * rate)
        val random = Random(seed)
        for (i in pcm.indices) pcm[i] = (random.nextGaussian() * 0.02).toFloat()
        fun hit(ms: Double, amplitude: Double, hz: Double, decayMs: Double) {
            val start = (ms * rate / 1000).toInt()
            for (k in 0 until (decayMs * 5 * rate / 1000).toInt()) {
                val i = start + k
                if (i >= pcm.size) break
                val t = k.toDouble() / rate
                val carrier = if (hz > 0) sin(2 * PI * hz * t) else random.nextGaussian()
                pcm[i] += (amplitude * carrier * exp(-t * 1000 / decayMs)).toFloat()
            }
        }
        val beats = generateSequence(firstBeatMs) { it + 500.0 }.takeWhile { it < seconds * 1000 - 600 }.toList()
        beats.forEach { hit(it, 0.7, hz, decayMs) }
        beats.filterIndexed { i, _ -> i % 3 != 1 }.forEach { hit(it + 250, 0.25, 0.0, 12.0) }
        listOf(130.0, 760.0, 1390.0, 2230.0, 3170.0, 4410.0, 5650.0).forEach { hit(firstBeatMs + it, 0.25, 0.0, 12.0) }
        return pcm to beats
    }

    @Test
    fun marksTheBeatsOfA120BpmClickTrack() {
        for ((first, seed) in listOf(430.0 to 1L, 90.0 to 2L, 275.0 to 3L, 611.0 to 4L, 333.0 to 5L, 205.0 to 6L)) {
            val thump = seed % 2 == 1L
            val (pcm, truth) = track(30, first, seed, if (thump) 200.0 else 1000.0, if (thump) 40.0 else 10.0)
            val found = Beats.detect(pcm, rate)
            val missed = truth.filter { t -> found.none { abs(it - t) <= frameMs } }
            assertTrue("first beat $first: missed ${missed.size} of ${truth.size}: found ${found.take(8)}", missed.isEmpty())
            val extra = found.filter { f -> truth.none { abs(f - it) <= frameMs } }
            assertTrue("first beat $first: extra beats $extra", extra.isEmpty())
        }
    }

    @Test
    fun keepsMarkingThroughQuietBarsAtAFractionalTempo() {
        val pcm = FloatArray(120 * rate)
        val random = Random(7)
        for (i in pcm.indices) pcm[i] = (random.nextGaussian() * 0.002).toFloat()
        val truth = generateSequence(250.0) { it + 60_000 / 97.3 }.takeWhile { it < 119_000 }.toList()
        for (beat in truth) {
            val amplitude = if (beat in 40_000.0..60_000.0) 0.05 else 0.7
            val start = (beat * rate / 1000).toInt()
            for (k in 0 until minOf(rate / 5, pcm.size - start)) {
                val t = k.toDouble() / rate
                pcm[start + k] += (amplitude * sin(2 * PI * 200 * t) * exp(-t * 25)).toFloat()
            }
        }
        val found = Beats.detect(pcm, rate)
        val missed = truth.filter { t -> found.none { abs(it - t) <= frameMs } }
        assertTrue("missed ${missed.size} of ${truth.size}: ${missed.take(8)}", missed.isEmpty())
        val extra = found.filter { f -> truth.none { abs(f - it) <= frameMs } }
        assertTrue("extra beats $extra", extra.isEmpty())
    }

    @Test
    fun marksAHitRightAtTheEndOfTheClip() {
        val truth = List(20) { 250.0 + 500 * it }
        val pcm = FloatArray(((truth.last() + 45) * rate / 1000).toInt())
        for (beat in truth) {
            val start = (beat * rate / 1000).toInt()
            for (k in 0 until minOf(rate / 5, pcm.size - start)) {
                val t = k.toDouble() / rate
                pcm[start + k] += (0.7 * sin(2 * PI * 200 * t) * exp(-t * 25)).toFloat()
            }
        }
        val found = Beats.detect(pcm, rate)
        assertTrue("found ${found.takeLast(3)}", found.any { abs(it - truth.last()) <= frameMs })
    }

    @Test
    fun silenceHasNoBeats() {
        assertTrue(Beats.detect(FloatArray(10 * rate), rate).isEmpty())
    }

    @Test
    fun chunkedAnalysisGivesTheSameBeatsAsOneBuffer() {
        val (pcm, _) = track(30, 430.0, 1L, 200.0, 40.0)
        val whole = Beats.detect(pcm, rate)
        assertTrue(whole.size > 40)
        for (size in listOf(1, 367, 368, 369, 511, 512, 513, 4096, 16000, 100_003)) {
            val stream = Beats.Stream(rate)
            var at = 0
            while (at < pcm.size) {
                val count = minOf(size, pcm.size - at)
                stream.add(pcm.copyOfRange(at, at + count), count)
                at += count
            }
            assertEquals("chunks of $size", whole, stream.beats())
        }
    }

    @Test
    fun aChunkMayBeOnlyPartlyUsed() {
        val (pcm, _) = track(20, 90.0, 2L, 1000.0, 10.0)
        val stream = Beats.Stream(rate)
        val padded = FloatArray(5000)
        var at = 0
        while (at < pcm.size) {
            val count = minOf(3000, pcm.size - at)
            System.arraycopy(pcm, at, padded, 0, count)
            padded.fill(9f, count, padded.size)
            stream.add(padded, count)
            at += count
        }
        assertEquals(Beats.detect(pcm, rate), stream.beats())
    }

    @Test
    fun sustained808BassTriggersOnlyOnTrueAttacks() {
        val hiRate = Beats.ANALYSIS_RATE
        val seconds = 12
        val pcm = FloatArray(seconds * hiRate)
        val stepMs = 60_000.0 / 140.0
        val truth = generateSequence(300.0) { it + stepMs }.takeWhile { it < seconds * 1000 - 500 }.toList()
        for (beat in truth) {
            val start = (beat * hiRate / 1000).toInt()
            val len = minOf((0.32 * hiRate).toInt(), pcm.size - start)
            for (k in 0 until len) {
                val t = k.toDouble() / hiRate
                val pitch = 58.0 + 70.0 * exp(-t * 45.0)
                pcm[start + k] += (0.85 * sin(2 * PI * pitch * t) * exp(-t * 5.0)).toFloat()
            }
        }
        val analysis = Beats.analyze(pcm, hiRate)
        val found = analysis.pick(BeatBand.Bass, BeatMode.Beats, 0.5f).map { it.atMs }
        val missed = truth.filter { t -> found.none { abs(it - t) <= 40.0 } }
        val extra = found.filter { f -> truth.none { abs(f - it) <= 40.0 } }
        assertTrue("808 missed ${missed.size}/${truth.size}: found=${found.take(10)}", missed.isEmpty())
        assertTrue("808 extra ${extra.size}: $extra", extra.isEmpty())
    }

    @Test
    fun bandIsolationSeparatesBassKicksFromHighHats() {
        val hiRate = Beats.ANALYSIS_RATE
        val seconds = 12
        val pcm = FloatArray(seconds * hiRate)
        val kicks = generateSequence(250.0) { it + 1000.0 }.takeWhile { it < 11_000.0 }.toList()
        val hats = generateSequence(500.0) { it + 500.0 }.takeWhile { it < 11_500.0 }.toList()
        for (kMs in kicks) {
            val start = (kMs * hiRate / 1000).toInt()
            for (k in 0 until minOf((0.12 * hiRate).toInt(), pcm.size - start)) {
                val t = k.toDouble() / hiRate
                pcm[start + k] += (0.8 * sin(2 * PI * 75.0 * t) * exp(-t * 20.0)).toFloat()
            }
        }
        for (hMs in hats) {
            val start = (hMs * hiRate / 1000).toInt()
            for (k in 0 until minOf((0.04 * hiRate).toInt(), pcm.size - start)) {
                val t = k.toDouble() / hiRate
                pcm[start + k] += (0.45 * sin(2 * PI * 6500.0 * t) * exp(-t * 70.0)).toFloat()
            }
        }
        val analysis = Beats.analyze(pcm, hiRate)
        val bassHits = analysis.pick(BeatBand.Bass, BeatMode.Hits, 0.5f).map { it.atMs }
        val highHits = analysis.pick(BeatBand.High, BeatMode.Hits, 0.5f).map { it.atMs }
        assertTrue("bass missed kicks: $bassHits", kicks.all { k -> bassHits.any { abs(it - k) <= 35.0 } })
        assertTrue("bass leaked hats: $bassHits", bassHits.size <= kicks.size + 1)
        assertTrue("high missed hats: $highHits", hats.count { h -> highHits.any { abs(it - h) <= 35.0 } } >= hats.size - 1)
    }

    @Test
    fun shortThreeDropClipStillFindsEveryDrop() {
        val hiRate = Beats.ANALYSIS_RATE
        val pcm = FloatArray(3 * hiRate)
        val drops = listOf(400.0, 1250.0, 2200.0)
        for (d in drops) {
            val start = (d * hiRate / 1000).toInt()
            for (k in 0 until minOf((0.15 * hiRate).toInt(), pcm.size - start)) {
                val t = k.toDouble() / hiRate
                pcm[start + k] += (0.85 * sin(2 * PI * 110.0 * t) * exp(-t * 18.0)).toFloat()
            }
        }
        val found = Beats.detect(pcm, hiRate)
        assertEquals("found $found", drops.size, found.size)
        for (i in drops.indices) assertEquals(drops[i], found[i], 35.0)
    }

    @Test
    fun loudnessInvarianceProducesMatchingBeatsQuietOrLoud() {
        val (loud, truth) = track(16, 300.0, 9L, 180.0, 35.0)
        val quiet = FloatArray(loud.size) { loud[it] * 0.03f }
        val loudBeats = Beats.detect(loud, rate)
        val quietBeats = Beats.detect(quiet, rate)
        assertEquals("loud=${loudBeats.size} quiet=${quietBeats.size}", loudBeats.size, quietBeats.size)
        for (i in loudBeats.indices) assertEquals(loudBeats[i], quietBeats[i], 8.0)
        assertTrue(truth.all { t -> quietBeats.any { abs(it - t) <= frameMs } })
    }

    @Test
    fun fast175BpmAndSlow72BpmTracksTrackTrueTempo() {
        val hiRate = Beats.ANALYSIS_RATE
        for (bpm in listOf(72.0, 175.0)) {
            val stepMs = 60_000.0 / bpm
            val seconds = 16
            val pcm = FloatArray(seconds * hiRate)
            val truth = generateSequence(350.0) { it + stepMs }.takeWhile { it < seconds * 1000 - 400 }.toList()
            for (b in truth) {
                val start = (b * hiRate / 1000).toInt()
                for (k in 0 until minOf((0.08 * hiRate).toInt(), pcm.size - start)) {
                    val t = k.toDouble() / hiRate
                    pcm[start + k] += (0.8 * sin(2 * PI * 150.0 * t) * exp(-t * 28.0)).toFloat()
                }
            }
            val analysis = Beats.analyze(pcm, hiRate)
            assertEquals("bpm $bpm got ${analysis.bpm}", bpm, analysis.bpm, 4.0)
            val found = analysis.pick(BeatBand.All, BeatMode.Beats, 0.5f).map { it.atMs }
            val missed = truth.filter { t -> found.none { abs(it - t) <= 35.0 } }
            assertTrue("bpm $bpm missed ${missed.size}/${truth.size}", missed.isEmpty())
            assertTrue(analysis.waveform.any { it > 0.5f })
        }
    }

    @Test
    fun brickwallMasteredTrackWithSustainedVibratoSynthStillTracksBeats() {
        val hiRate = Beats.ANALYSIS_RATE
        val seconds = 16
        val pcm = FloatArray(seconds * hiRate)
        val stepMs = 60_000.0 / 132.0
        val truth = generateSequence(300.0) { it + stepMs }.takeWhile { it < seconds * 1000 - 400 }.toList()
        for (i in pcm.indices) {
            val t = i.toDouble() / hiRate
            val phase = 2 * PI * 440.0 * t + (18.0 / 5.5) * sin(2 * PI * 5.5 * t)
            pcm[i] = (0.35 * sin(phase) + 0.2 * sin(2 * PI * 220.0 * t)).toFloat()
        }
        for ((idx, b) in truth.withIndex()) {
            val start = (b * hiRate / 1000).toInt()
            for (k in 0 until minOf((0.14 * hiRate).toInt(), pcm.size - start)) {
                val t = k.toDouble() / hiRate
                val pitch = 55.0 + 95.0 * exp(-t * 50.0)
                pcm[start + k] += (0.9 * sin(2 * PI * pitch * t) * exp(-t * 14.0)).toFloat()
                if (idx % 2 == 1 && k < (0.06 * hiRate).toInt()) {
                    pcm[start + k] += (0.45 * sin(2 * PI * 1800.0 * t) * exp(-t * 45.0)).toFloat()
                }
            }
        }
        for (i in pcm.indices) pcm[i] = kotlin.math.tanh(pcm[i] * 2.4).toFloat()
        val analysis = Beats.analyze(pcm, hiRate)
        assertEquals("brickwall bpm ${analysis.bpm}", 132.0, analysis.bpm, 4.0)
        val found = analysis.pick(BeatBand.All, BeatMode.Beats, 0.5f).map { it.atMs }
        val missed = truth.filter { t -> found.none { abs(it - t) <= 40.0 } }
        val extra = found.filter { f -> truth.none { abs(f - it) <= 40.0 } }
        assertTrue("brickwall missed ${missed.size}/${truth.size}: found=${found.take(8)}", missed.isEmpty())
        assertTrue("brickwall extra ${extra.size}: $extra", extra.isEmpty())
    }

    @Test
    fun irregularSyncopatedDropPatternIsCapturedInHitsMode() {
        val hiRate = Beats.ANALYSIS_RATE
        val pcm = FloatArray(6 * hiRate)
        val hits = listOf(300.0, 520.0, 740.0, 1400.0, 1620.0, 1840.0, 2060.0, 3200.0, 4800.0)
        for (h in hits) {
            val start = (h * hiRate / 1000).toInt()
            for (k in 0 until minOf((0.11 * hiRate).toInt(), pcm.size - start)) {
                val t = k.toDouble() / hiRate
                pcm[start + k] += (0.85 * sin(2 * PI * 95.0 * t) * exp(-t * 22.0)).toFloat()
            }
        }
        val analysis = Beats.analyze(pcm, hiRate)
        val found = analysis.pick(BeatBand.All, BeatMode.Hits, 0.5f).map { it.atMs }
        assertEquals("found $found", hits.size, found.size)
        for (i in hits.indices) assertEquals(hits[i], found[i], 35.0)
    }
}
