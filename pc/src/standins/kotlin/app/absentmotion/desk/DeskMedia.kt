package app.absentmotion.desk

import app.absentmotion.media.MediaEngine
import java.awt.image.BufferedImage
import java.io.File

object DeskMedia {
    private const val PROBES = 512
    private const val FRAME_BYTES = 48L shl 20
    private const val SMALL_SIDE = 1024

    private val probes = object : LinkedHashMap<String, Map<String, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>) = size > PROBES
    }
    private val frames = LinkedHashMap<String, BufferedImage>(64, 0.75f, true)
    private var frameBytes = 0L
    @Volatile internal var probeReads = 0
        private set
    @Volatile internal var frameReads = 0
        private set

    private fun version(file: File): String = "${file.absolutePath}\n${file.length()}\n${file.lastModified()}"

    fun probe(file: File): Map<String, String> {
        val key = version(file)
        synchronized(probes) { probes[key] }?.let { return it }
        probeReads++
        return read(file).also { found -> if (found.isNotEmpty()) synchronized(probes) { probes[key] = found } }
    }

    private fun read(file: File): Map<String, String> = runCatching {
        val json = org.json.JSONObject(MediaEngine.current.probe(file, "stream=codec_type,width,height:stream_tags=rotate:stream_side_data=rotation:format=duration:format_tags=title,artist,album"))
        val out = HashMap<String, String>()
        val streams = json.optJSONArray("streams")
        for (i in 0 until (streams?.length() ?: 0)) {
            val s = streams!!.getJSONObject(i)
            if (s.optString("codec_type") == "video" && "width" !in out) { out["width"] = "${s.optInt("width")}"; out["height"] = "${s.optInt("height")}"; s.optJSONObject("tags")?.optString("rotate")?.takeIf { it.isNotEmpty() }?.let { out["rotation"] = it }
                s.optJSONArray("side_data_list")?.let { list -> (0 until list.length()).firstNotNullOfOrNull { list.getJSONObject(it).optDouble("rotation").takeIf { r -> r.isFinite() } } }
                    ?.let { out["rotation"] = "${((-Math.round(it / 90.0).toInt() * 90) % 360 + 360) % 360}" } }
            if (s.optString("codec_type") == "audio") out["audio"] = "1"
        }
        json.optJSONObject("format")?.let { f ->
            f.optString("duration").toDoubleOrNull()?.let { out["duration"] = "${(it * 1000).toLong()}" }
            f.optJSONObject("tags")?.let { t -> listOf("title", "artist", "album").forEach { k -> t.optString(k).takeIf { it.isNotEmpty() }?.let { out[k] = it } } }
        }
        out
    }.getOrDefault(emptyMap())

    fun frame(file: File, timeMs: Long, maxSide: Int): BufferedImage? {
        if (maxSide > SMALL_SIDE) return still(file, timeMs, maxSide)
        val key = "${version(file)}\n$timeMs\n$maxSide"
        synchronized(frames) { frames[key] }?.let { return copy(it) }
        val made = still(file, timeMs, maxSide) ?: return null
        synchronized(frames) {
            frames.put(key, made)?.let { frameBytes -= bytes(it) }
            frameBytes += bytes(made)
            val oldest = frames.entries.iterator()
            while (frameBytes > FRAME_BYTES && oldest.hasNext()) { frameBytes -= bytes(oldest.next().value); oldest.remove() }
        }
        return copy(made)
    }

    private fun still(file: File, timeMs: Long, maxSide: Int): BufferedImage? {
        frameReads++
        return runCatching { MediaEngine.current.still(file, timeMs, maxSide) }.getOrNull()
    }

    private fun bytes(image: BufferedImage): Long = image.width.toLong() * image.height * 4

    private fun copy(image: BufferedImage): BufferedImage = BufferedImage(image.colorModel, image.copyData(null), image.isAlphaPremultiplied, null)
}
