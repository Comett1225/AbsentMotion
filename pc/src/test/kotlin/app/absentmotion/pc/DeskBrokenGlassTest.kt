package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import org.json.JSONObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

class DeskBrokenGlassTest {
    private val out = File("build/broken-glass").canonicalFile
    private val w = 480
    private val h = 320

    private fun picture(): String {
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) {
            val stripe = if ((x / 24) % 2 == 0) 0 else 30
            image.setRGB(x, y, Color(40 + 140 * x / w, 60 + stripe, 60 + 120 * y / h).rgb)
        }
        val file = File(out, "picture.png")
        ImageIO.write(image, "png", file)
        return file.toURI().toString().replaceFirst("file:/", "file:///")
    }

    private fun scene(uri: String, effect: String) = Scene.parse("""<scene title="g" width="$w" height="$h" fps="30" totalTime="999" bgcolor="#ff000000">
<media uri="$uri" filename="p.png" title="p.png" type="image/png" width="$w" height="$h"/>
<shape id="1" startTime="0" endTime="999" fillType="media" fillImage="$uri" mediaFillMode="fill" s=".rect"><transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>$effect</shape></scene>""")

    private fun broken(debris: Int?) = """<effect id="absent.brokenglass">${debris?.let { """<property name="debris" type="float" value="$it"/>""" } ?: ""}</effect>"""

    private fun ByteArray.channel(i: Int, c: Int) = this[i * 4 + c].toInt() and 255

    private fun ByteArray.cracks(): Int = (0 until w * h).count { i -> (0..2).all { channel(i, it) > 205 } }

    private fun ByteArray.mean(c: Int): Double = (0 until w * h).sumOf { channel(it, c) }.toDouble() / (w * h)

    @Test fun thePictureBreaksIntoShiftedShardsWithCrackLines() = runBlocking {
        out.deleteRecursively()
        out.mkdirs()
        System.setProperty("am.data", out.resolve("data").path)
        val uri = picture()
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            assertEquals("ok", engine.effects.first { it.definitions.isNotEmpty() }.find("absent.brokenglass")?.status)
            fun render(effect: String): ByteArray = runBlocking {
                val s = scene(uri, effect)
                checkNotNull(engine.exportSession(s.toXml()) { still(s.frameStart(5), w, h) })
            }
            val plain = render("")
            val shattered = render(broken(null))
            assertEquals("the default is Debris 15", shattered.toList(), render(broken(15)).toList())
            assertEquals("the picture has no white of its own", 0, plain.cracks())
            val lines = shattered.cracks()
            assertTrue("crack lines are drawn: $lines", lines > w * h / 100 && lines < w * h / 4)
            val moved = (0 until w * h).count { i -> (0..2).any { abs(shattered.channel(i, it) - plain.channel(i, it)) > 12 } }
            assertTrue("shards are shifted: $moved", moved > w * h / 5)
            for (c in 0..2) assertTrue("the shards keep the picture's colors (channel $c)", abs(shattered.mean(c) - plain.mean(c)) < 18)
            val few = render(broken(1))
            val many = render(broken(30))
            assertTrue("more Debris breaks it into more pieces: ${few.cracks()} < $lines < ${many.cracks()}", few.cracks() < lines && lines < many.cracks())
            assertTrue("the frame stays filled", (0 until w * h).none { i -> (0..2).all { shattered.channel(i, it) < 8 } })
        } finally {
            engine.close()
        }
    }

    private val fresh = EffectDefinition.parse(JSONObject(File("../shared/assets/effects/brokenglass.json").readText()))
    private val saved = EffectDefinition.parse(JSONObject().put("id", "brokenglass540").put("name", "Broken Glass 5.4.0").put("category", "distort")
        .put("description", "x").put("params", org.json.JSONArray().put(JSONObject().put("id", "debris").put("label", "Debris").put("type", "float")
            .put("default", 15).put("min", 1).put("max", 30).put("step", 1))).put("sksl", OldShader))

    private fun gradient(effect: String) = """<scene width="$w" height="$h" totalTime="999" fps="30" bgcolor="#00000000">""" +
        """<shape id="1" startTime="0" endTime="999" fillType="gradient" s=".rect"><transform><location value="${w / 2},${h / 2},0"/></transform>""" +
        """<property name="size" type="vec2" value="${w / 2},${h / 2}"/><gradient type="linear" startColor="#ffff7a00" endColor="#ff00c2ff" start="0,0" end="1,1"/>$effect</shape></scene>"""

    private fun stills(vararg scenes: String): List<ByteArray> {
        val handle = DesktopNative.create()
        try {
            for (d in listOf(fresh, saved)) assertEquals("ok", DesktopNative.loadEffect(handle, d.runtimeXml()).substringBefore('\n'))
            return scenes.map { xml -> assertEquals(null, DesktopNative.setScene(handle, xml)); DesktopNative.still(handle, 0.0, w, h, true)!! }
        } finally { DesktopNative.destroy(handle) }
    }

    private fun shatter(vararg values: Pair<String, String>): String {
        val node = fresh.instance()
        return node.copy(children = node.children.map { p -> values.firstOrNull { it.first == p["name"] }?.let { p.with("value", it.second) } ?: p }).toXml().substringAfter("?>")
    }

    private fun ByteArray.changed(other: ByteArray) = (0 until w * h).count { i -> (0..3).any { abs(channel(i, it) - other.channel(i, it)) > 8 } }

    private fun ByteArray.clear() = (0 until w * h).count { channel(it, 3) < 8 }

    @Test fun savedEffectsDrawExactlyLikeVersion540() {
        for (debris in listOf(null, 1, 15, 30)) {
            val property = debris?.let { """<property name="debris" type="float" value="$it"/>""" } ?: ""
            val (now, before) = stills(gradient("""<effect id="absent.brokenglass">$property</effect>"""), gradient("""<effect id="absent.brokenglass540">$property</effect>"""))
            assertTrue("debris $debris", now.contentEquals(before))
        }
    }

    @Test fun shatterStartsWholeThenCracksThenFliesApart() {
        val plain = stills(gradient(""))[0]
        val frames = stills(*listOf("0", "0.1", "0.22", "0.5", "1").map { gradient(shatter("progress" to it)) }.toTypedArray())
        assertTrue("a new Broken Glass shatters", fresh.instance().children.any { it["name"] == "style" && it["value"] == "1.000000" })
        assertTrue("progress 0 is the untouched picture", frames[0].contentEquals(plain))
        fun ByteArray.lines() = (0 until w * h).count { i -> (0..2).all { channel(i, it) > plain.channel(i, it) + 30 } }
        val cracked = frames[2].lines()
        assertTrue("cracks spread out before anything moves: ${frames[1].lines()} < $cracked < ${w * h / 6}", frames[1].lines() in 1 until cracked && cracked < w * h / 6)
        assertEquals("nothing falls out while it only cracks", plain.clear(), frames[2].clear())
        assertTrue("shards fly apart and leave gaps: ${frames[3].clear()}", frames[3].clear() > plain.clear() + w * h / 50)
        assertTrue("at the end most of the pane has gone: ${frames[4].clear()}", frames[4].clear() > frames[3].clear())
        val again = stills(gradient(shatter("progress" to "0.5")), gradient(shatter("progress" to "0.51")), gradient(shatter("progress" to "0.5", "seed" to "7")))
        assertTrue("the same frame draws the same", again[0].contentEquals(frames[3]))
        assertTrue("one small step moves the shards a little: ${again[1].changed(again[0])}", again[1].changed(again[0]) < w * h / 6)
        assertTrue("another seed breaks it another way", again[2].changed(again[0]) > w * h / 20)
    }

    @Test fun theImpactPointIsWhereTheCracksStart() {
        val plain = stills(gradient(""))[0]
        fun centre(p: ByteArray): Pair<Double, Double> {
            val lit = (0 until w * h).filter { i -> (0..2).any { abs(p.channel(i, it) - plain.channel(i, it)) > 40 } }
            return lit.map { it % w }.average() to lit.map { it / w }.average()
        }
        val (x, y) = centre(stills(gradient(shatter("progress" to "0.03", "impact" to "0.25,0.3")))[0])
        assertTrue("cracks begin near the impact point: $x, $y", abs(x - w * 0.25) < w * 0.08 && abs(y - h * 0.3) < h * 0.1)
    }
}

private const val OldShader = """uniform shader image;
uniform float2 size;
uniform float time;
uniform float debris;
float2 hash22(float2 p) {
    float3 q = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.xx + q.yz) * q.zy);
}
half4 main(float2 coord) {
    if (coord.x < 0.0 || coord.y < 0.0 || coord.x > size.x || coord.y > size.y) return image.eval(coord);
    float s = max(min(size.x, size.y), 1.0);
    float k = clamp(debris, 1.0, 30.0);
    float n = floor(4.0 + k * 0.75);
    float scale = n / 6.2831853;
    float2 c = float2(0.47, 0.44) * size;
    float2 d = coord - c;
    float r = length(d);
    float r0 = 0.03 * s;
    float2 w = float2(log(r + r0) * scale, (atan(d.y, d.x) / 6.2831853 + 0.5) * n);
    float2 cell = floor(w);
    float2 f = w - cell;
    float best = 8.0;
    float2 nearest = float2(0.0);
    float2 piece = float2(0.0);
    float2 seat = float2(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            float2 g = float2(float(i), float(j));
            float2 id = float2(cell.x + g.x, mod(cell.y + g.y, n));
            float2 o = 0.15 + 0.7 * hash22(id + 3.17);
            float2 v = g + o - f;
            float dd = dot(v, v);
            if (dd < best) { best = dd; nearest = v; piece = id; seat = cell + g + o; }
        }
    }
    float edge = 8.0;
    for (int j = -2; j <= 2; j++) {
        for (int i = -2; i <= 2; i++) {
            float2 g = float2(float(i), float(j));
            float2 id = float2(cell.x + g.x, mod(cell.y + g.y, n));
            float2 v = g + 0.15 + 0.7 * hash22(id + 3.17) - f;
            float2 diff = v - nearest;
            if (dot(diff, diff) > 0.00001) edge = min(edge, dot(0.5 * (nearest + v), normalize(diff)));
        }
    }
    float rs = max(exp(seat.x / scale) - r0, 0.0);
    float ang = (seat.y / n - 0.5) * 6.2831853;
    float2 way = float2(cos(ang), sin(ang));
    float2 centre = c + rs * way;
    float2 h = hash22(piece + 17.31);
    float2 h2 = hash22(piece + 41.73);
    float amp = s * (0.004 + 0.0012 * k);
    float2 shift = way * amp * (0.4 + 0.8 * h.x) + float2(-way.y, way.x) * amp * (h.y - 0.5);
    float turn = (h2.x - 0.5) * 2.0 * radians(0.8 + 0.15 * k);
    float2 q = coord - centre - shift;
    float cs = cos(turn), sn = sin(turn);
    float2 from = centre + float2(cs * q.x + sn * q.y, -sn * q.x + cs * q.y);
    half4 col = image.eval(clamp(from, float2(0.5), size - 0.5));
    float3 rgb = float3(col.rgb) * (1.0 + (h2.y - 0.5) * 0.16);
    float px = edge * (r + r0) / scale;
    float lw = max(1.2, s / 600.0);
    float core = 1.0 - smoothstep(lw * 0.35, lw, px);
    float rim = (1.0 - smoothstep(lw, lw * 3.0, px)) * (1.0 - core);
    rgb = mix(rgb * (1.0 - 0.3 * rim), float3(0.93) * float(col.a), 0.8 * core);
    return half4(half3(min(rgb, float3(col.a))), col.a);
}
"""
