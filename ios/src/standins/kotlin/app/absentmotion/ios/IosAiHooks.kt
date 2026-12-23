package app.absentmotion.ios

import app.absentmotion.ai.AiAction
import app.absentmotion.ai.AiTools
import app.absentmotion.ai.CaptionModel
import app.absentmotion.ai.CaptionStyle
import app.absentmotion.ai.EnhanceMode
import app.absentmotion.ai.EnhanceOptions
import app.absentmotion.ai.RemoveSelection
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.Smoothing
import app.absentmotion.ai.addCaptions
import app.absentmotion.ai.recogniseCaptions
import app.absentmotion.audio.AudioFx
import app.absentmotion.audio.FxKind
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.soundUri
import app.absentmotion.audio.withAudioEffects
import app.absentmotion.ai.aiMarks
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.FACE_EFFECT
import app.absentmotion.editor.FaceMode
import app.absentmotion.editor.FacePick
import app.absentmotion.editor.TrackMode
import app.absentmotion.editor.lookForFaces
import app.absentmotion.editor.runFaceTracking
import app.absentmotion.editor.runTracking
import app.absentmotion.editor.startTracking
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.model.Layer
import app.absentmotion.model.Pt
import app.absentmotion.model.XmlNode
import app.absentmotion.model.addEffect
import app.absentmotion.model.effects
import java.io.Closeable
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object IosAiHooks {
    private val scope = MainScope()

    private fun say(text: String) = platform.Foundation.NSLog(("AMHook ai " + text).replace("%", "%%"))

    private fun ms(since: Long) = (System.nanoTime() - since) / 1_000_000

    private fun EditorState.layerAt(arg: String?): Layer = arg?.toIntOrNull()?.let { scene.layers.getOrNull(it - 1) } ?: selected ?: scene.layers.first()

    suspend fun run(host: IosAppState, line: String) {
        val state = host.editor ?: return say("no editor")
        val context = host.context
        val words = line.split(' ')
        val layer = state.layerAt(words.getOrNull(1))
        say("${words[0]} on ${layer.label.ifEmpty { layer.kind }} (${layer.id})")
        val start = System.nanoTime()
        when (words[0]) {
            "captions" -> {
                if (!CaptionModel.installed(context)) {
                    var shown = -1
                    CaptionModel.download(context) { f -> (f * 10).toInt().let { if (it != shown) { shown = it; say("download ${it * 10}% after ${ms(start)} ms") } } }
                    say("model downloaded in ${ms(start)} ms, ${CaptionModel.file(context).length()} bytes")
                }
                val began = System.nanoTime()
                val style = CaptionStyle()
                val chunks = recogniseCaptions(context, state.scene, emptyList(), style) { _, _ -> }
                val took = ms(began)
                val seconds = (state.scene.totalTime + 1) / 1000.0
                say("captions ${chunks.size} chunks in $took ms for $seconds s of project, ${"%.1f".format(seconds * 1000 / took)}x real time: ${chunks.joinToString(" | ") { "${it.startMs}-${it.endMs} ${it.text}" }}")
                state.addCaptions(chunks, style, state.engine.fonts ?: FontLibrary(context))
            }
            "fx" -> withContext(Dispatchers.IO) {
                val sound = state.scene.layers.first { it.soundUri != null }
                fun render(effects: List<AudioFx>): FloatArray {
                    val scene = state.scene.update(sound.id) { it.withAudioEffects(effects) }
                    val mix = checkNotNull(OfflineMix.of(context, scene, Resampler.ULTRA))
                    try { return (mix as app.absentmotion.export.FloatMix).floats(0, 3_000_000) } finally { (mix as? Closeable)?.close() }
                }
                val dry = render(emptyList())
                fun rms(a: FloatArray) = sqrt(a.fold(0.0) { s, v -> s + v * v } / a.size)
                say("fx dry rms ${"%.4f".format(rms(dry))}")
                for (kind in FxKind.entries) {
                    val began = System.nanoTime()
                    val fx = AudioFx.of(kind).let { f -> kind.params.fold(f) { acc, p -> if (p.max > p.default) acc.with(p, p.default + (p.max - p.default) * 0.6f) else acc } }
                    val wet = render(listOf(fx))
                    val diff = sqrt(wet.indices.fold(0.0) { s, i -> s + (wet[i] - dry[i]).let { it * it } } / wet.size)
                    say("fx ${kind.xml} rms ${"%.4f".format(rms(wet))} change ${"%.4f".format(diff)} in ${ms(began)} ms")
                }
            }
            "faces" -> {
                val index = layer.effects.size
                state.edit { s -> s.update(layer.id) { it.addEffect(XmlNode("effect", linkedMapOf("id" to FACE_EFFECT))) } }
                val mode = FaceMode(layer.id, index)
                state.drawing = mode
                state.lookForFaces(context, mode, state.frame)
                val faces = mode.faces.orEmpty()
                say("faces ${faces.size} in ${ms(start)} ms: ${faces.joinToString { "(${it.x.toInt()},${it.y.toInt()} size ${it.size.toInt()})" }} ${mode.message}")
                val first = faces.firstOrNull() ?: return
                val began = System.nanoTime()
                state.runFaceTracking(context, mode, FacePick(mode.facesPts, first), scope)
                while (mode.running) delay(100)
                say("face tracking ${ms(began)} ms: ${mode.message} effect ${state.scene.layer(layer.id)?.effects?.getOrNull(index)?.children?.map { it.name }}")
            }
            "fps" -> state.edit { app.absentmotion.model.Scene(it.node.with("fps", words[1])) }
            "smoothtest" -> try {
                val media = state.scene.media(layer.mediaFill!!.uri)!!
                val out = withContext(Dispatchers.IO) { app.absentmotion.ai.ClipSmooth.run(context, state.engine, layer, media, state.scene.fps, Smoothing(FrameInterpolation.entries.first { it.name.equals(words[2], ignoreCase = true) })) { f, m -> say("smooth $f $m") } }
                say("smoothtest ${out.file} in ${ms(start)} ms")
            } catch (e: Exception) { say("smoothtest ${e.stackTraceToString()}") }
            "track" -> {
                state.selectedId = layer.id
                state.startTracking()
                val mode = state.drawing as? TrackMode ?: return say("track: not a video")
                if (words.size >= 4) mode.points.apply { clear(); add(Pt(words[2].toFloat(), words[3].toFloat())) }
                state.runTracking(context, mode, scope, resume = false)
                while (mode.running) delay(100)
                say("tracking ${ms(start)} ms: ${mode.message} frames ${mode.motion.size}")
            }
            else -> {
                val action = AiAction.entries.firstOrNull { it.name.equals(words[0], ignoreCase = true) } ?: return say("unknown $line")
                val tools = AiTools(context, state, scope)
                when {
                    words.size < 3 -> Unit
                    action == AiAction.Enhance -> tools.enhance = EnhanceOptions(EnhanceMode.entries.first { it.name.equals(words[2], ignoreCase = true) })
                    action == AiAction.Smooth -> tools.smoothing = Smoothing(FrameInterpolation.entries.first { it.name.equals(words[2], ignoreCase = true) })
                    action == AiAction.Remove -> tools.removal = RemoveSelection(taps = listOf(words[2].toFloat() to words[3].toFloat()))
                }
                tools.apply(action, confirmed = true, target = layer.id)
                tools.risk?.proceed?.invoke()
                var shown = ""
                while (tools.running != null || tools.risk != null) {
                    delay(200)
                    tools.risk?.let { say("asks ${it.risks.map { r -> r.key }}"); it.proceed() }
                    val now = "${(tools.progress * 100).toInt()}% ${tools.message}"
                    if (now != shown) { shown = now; say("${action.name} $now after ${ms(start)} ms") }
                }
                val after = state.scene.layer(layer.id)
                say("${action.name} done in ${ms(start)} ms: ${tools.message} retry ${tools.retry} marks ${after?.aiMarks?.map { it.kind }} media ${after?.mediaFill?.uri ?: after?.soundUri}")
            }
        }
    }
}
