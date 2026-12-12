@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package app.absentmotion.ios

import app.absentmotion.brushes.BrushImportError
import app.absentmotion.brushes.CustomBrush
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.KeyTarget
import app.absentmotion.export.Codec
import app.absentmotion.export.DeskEncoders
import app.absentmotion.export.EncoderTrouble
import app.absentmotion.export.ExportDebug
import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.Exporter
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.media.deviceMedia
import app.absentmotion.tools.custom.ToolHttp
import app.absentmotion.tools.custom.signed
import app.absentmotion.tools.custom.unzipTool
import app.absentmotion.ui.editor.MediaPicks
import app.absentmotion.ui.editor.addPicked
import app.absentmotion.ui.home.HomeChrome
import app.absentmotion.ui.home.SettingsSection
import app.absentmotion.ui.home.Updates
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object IosHooks {
    private val inbox get() = File(IosOs.cacheDir, "hook.txt")

    fun start(app: IosAppState, scope: CoroutineScope) {
        if (!kotlin.native.Platform.isDebugBinary) return
        scope.launch {
            while (true) {
                delay(400)
                val lines = withContext(Dispatchers.IO) { inbox.takeIf { it.isFile }?.readLines()?.also { inbox.delete() } } ?: continue
                for (line in lines.filter { it.isNotBlank() }) runCatching { run(app, line.trim()) }.onFailure { say("failed $line: $it") }
            }
        }
    }

    private fun say(text: String) = platform.Foundation.NSLog(("AMHook " + text).replace("%", "%%"))

    private suspend fun run(app: IosAppState, line: String) {
        val command = line.substringBefore(' ')
        val arg = line.substringAfter(' ', "")
        when (command) {
            "open" -> app.store.list().firstOrNull { it.title.equals(arg, ignoreCase = true) }?.let { app.open(it.id) } ?: say("no project $arg")
            "dismiss" -> { app.whatsNew = null; Updates.answer = null }
            "close" -> app.close()
            "play" -> app.editor?.playing = true
            "stop" -> app.editor?.playing = false
            "export" -> app.editor?.let { it.playing = false; it.exportOpen = true }
            "exportclose" -> app.editor?.let { it.exportOpen = false }
            "newproject" -> { HomeChrome.settingsAsked = false; HomeChrome.newAsked = true }
            "settings" -> {
                HomeChrome.settingsSection = if (arg.equals("projects", ignoreCase = true)) SettingsSection.Projects else null
                HomeChrome.settingsAsked = true
            }
            "setupqa" -> {
                val wav = File(IosOs.cacheDir, "qa_beat.wav")
                withContext(Dispatchers.IO) {
                    val rate = 48000
                    val samples = rate * 4
                    val dataLen = samples * 2
                    val buf = java.nio.ByteBuffer.allocate(44 + dataLen).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    buf.put("RIFF".encodeToByteArray()).putInt(36 + dataLen).put("WAVE".encodeToByteArray())
                    buf.put("fmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                    buf.put("data".encodeToByteArray()).putInt(dataLen)
                    val pcm = FloatArray(samples)
                    val stepMs = 60_000.0 / 128.0
                    var beatMs = 250.0
                    var idx = 0
                    while (beatMs < 3800.0) {
                        val start = (beatMs * rate / 1000.0).toInt()
                        val len = minOf((0.14 * rate).toInt(), samples - start)
                        for (k in 0 until len) {
                            val t = k.toDouble() / rate
                            val freq = 58.0 + 92.0 * kotlin.math.exp(-t * 48.0)
                            var v = 0.85 * kotlin.math.sin(2 * kotlin.math.PI * freq * t) * kotlin.math.exp(-t * 16.0)
                            if (idx % 2 == 1 && k < (0.05 * rate).toInt()) {
                                v += 0.4 * kotlin.math.sin(2 * kotlin.math.PI * 1650.0 * t) * kotlin.math.exp(-t * 50.0)
                            }
                            pcm[start + k] = (pcm[start + k] + v).toFloat().coerceIn(-1f, 1f)
                        }
                        beatMs += stepMs
                        idx++
                    }
                    for (s in pcm) buf.putShort((s * 30000f).toInt().coerceIn(-32768, 32767).toShort())
                    wav.writeBytes(buf.array())
                }
                val uri = android.net.Uri.fromFile(wav).toString()
                val scene = Scene.parse(
                    """
                    <scene title="QA Showcase" width="1080" height="1920" fps="60" totalTime="4000" bgcolor="#ff141824">
                      <shape id="1" startTime="0" endTime="4000" s=".rect" fillType="color">
                        <transform>
                          <location value="540,960,0"/>
                          <opacity><kf t="0" v="0.4"/><kf t="1" v="1.0" e="cyclic 0.2857143 0.0 0.5 0.0 0.0 0.25 1.0"/></opacity>
                        </transform>
                        <fillColor value="#ff3d8bff"/>
                        <property name="size" type="vec2" value="480,480"/>
                        <stroke enabled="true" color="#ffff8844" size="10"/>
                        <effect id="absent.turbulence">
                          <property name="magnitude" type="float" value="0.25"/>
                          <property name="seed" type="float" value="1.5"/>
                        </effect>
                        <effect id="absent.glow">
                          <property name="radius" type="float" value="40"/>
                        </effect>
                      </shape>
                      <audio id="2" startTime="0" endTime="4000" src="$uri">
                        <gain value="2.5"/>
                      </audio>
                    </scene>
                    """.trimIndent(),
                )
                val id = withContext(Dispatchers.IO) { app.store.create(scene) }
                app.open(id)
                app.editor?.let { st ->
                    st.selectedId = 1L
                    st.frame = 90
                }
            }
            "panel" -> app.editor?.let { st ->
                st.exportOpen = false
                st.volumeOpen = false
                st.easingOpen = false
                st.beatMarkersOpen = false
                st.beatLinkOpen = false
                st.effectIndex = -1
                when (arg.lowercase()) {
                    "opacity" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.Blending
                        st.keyTarget = KeyTarget(PropRef.Opacity, "1")
                    }
                    "opacitygraph" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.Blending
                        st.keyTarget = KeyTarget(PropRef.Opacity, "1")
                        delay(350)
                        st.easingOpen = true
                    }
                    "border" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.BorderShadow
                    }
                    "effects" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.Effects
                    }
                    "effect0" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.Effects
                        st.effectIndex = 0
                    }
                    "volume" -> {
                        st.selectedId = 2L
                        st.panel = EditorPanel.Tools
                        st.volumeOpen = true
                    }
                    "audiotools" -> {
                        st.selectedId = 2L
                        st.panel = EditorPanel.Tools
                    }
                    "beatmarkers" -> {
                        st.selectedId = 2L
                        st.panel = EditorPanel.Tools
                        delay(200)
                        st.beatMarkersOpen = true
                    }
                    "beatlink" -> {
                        st.selectedId = 2L
                        st.panel = EditorPanel.Tools
                        delay(200)
                        st.beatLinkOpen = true
                    }
                    "effectbrowser" -> {
                        st.selectedId = 1L
                        st.panel = EditorPanel.Effects
                        st.effectBrowserOpen = true
                    }
                }
            }
            "exportvideo" -> app.editor?.let { st ->
                val settings = ExportSettings(shortSide = 720, fps = 30, codec = Codec.H264)
                val exporter = Exporter(app.context, app.engine, MediaStoreExport(app.context))
                val started = System.currentTimeMillis()
                val res = exporter.export(ExportKind.Video, st.project, settings, st.exportFrame, "qa-sim") { }
                val bytes = res.uris.sumOf { it.toFile()?.length() ?: 0L }
                say("exportvideo ok bytes=$bytes where=${res.where} ms=${System.currentTimeMillis() - started}")
            }
            "exportcancel" -> app.editor?.let { st ->
                val rounds = arg.toIntOrNull()?.coerceIn(1, 10) ?: 3
                val settings = ExportSettings(shortSide = 720, fps = 60, codec = Codec.H264)
                val exporter = Exporter(app.context, app.engine, MediaStoreExport(app.context))
                repeat(rounds) { r ->
                    val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                        runCatching { exporter.export(ExportKind.Video, st.project, settings, st.exportFrame, "qa-cancel-$r") { } }
                    }
                    delay(250)
                    job.cancel()
                    job.join()
                    say("exportcancel round=${r + 1}/$rounds ok")
                }
            }
            "openfile" -> app.openFiles(listOf(File(arg)))
            "add" -> MediaPicks.addPictures(listOf(android.net.Uri.fromFile(File(arg))))
            "page" -> HomeChrome.page = arg.toInt()
            "ai" -> IosAiHooks.run(app, arg)
            "http" -> withContext(Dispatchers.IO) {
                val host = arg.substringAfter("://").substringBefore('/')
                say("http " + runCatching { ToolHttp(listOf(host), false).text(arg, 1 shl 20).let { "${it.length} chars: ${it.take(60).replace('\n', ' ')}" } }.getOrElse { it.toString() })
            }
            "verify" -> withContext(Dispatchers.IO) {
                val files = unzipTool(File(arg).readBytes())
                val start = System.currentTimeMillis()
                val good = signed(files)
                val bad = signed(files + ("main.js" to (files.getValue("main.js") + " ".encodeToByteArray())))
                say("verify signed=$good tampered=$bad ${System.currentTimeMillis() - start} ms")
            }
            "software" -> ExportDebug.refuseHardware = arg == "on"
            "encoders" -> say("h264 ${DeskEncoders.video(Codec.H264)} hevc ${DeskEncoders.video(Codec.Hevc)} last ${EncoderTrouble.last}")
            "brushes" -> withContext(Dispatchers.IO) {
                File(app.context.filesDir, "brushes").listFiles().orEmpty().forEach { f ->
                    say("${f.name} ${f.length()} " + runCatching { CustomBrush.decode(f.readBytes()).name }.getOrElse { e -> "$e ${(e as? BrushImportError)?.problem}" })
                    runCatching {
                        java.util.zip.ZipInputStream(f.readBytes().inputStream()).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                say("entry ${entry.name} ${zip.readBytes().size}")
                            }
                        }
                    }.onFailure { say("zip $it ${it.stackTraceToString().lines().take(6)}") }
                }
            }
            "addmedia" -> app.editor?.let { state ->
                val file = deviceMedia(app.context).firstOrNull { it.name == arg } ?: return say("no media $arg")
                say("adding ${file.uri} video ${file.video} layers before ${state.scene.layers.size}")
                with(state) { addPicked(app.context, file.uri, video = file.video, svg = file.svg) }
                say("layers after ${state.scene.layers.size}")
            }
            "gallery" -> withContext(Dispatchers.IO) {
                val rows = IosHost.native?.galleryList().orEmpty()
                say("access ${IosGalleryAccess.level()} rows ${rows.size} first ${rows.firstOrNull()}")
                say("media ${deviceMedia(app.context).map { it.name + " " + it.uri }}")
            }
            else -> say("unknown $line")
        }
        say("done $line")
    }
}
