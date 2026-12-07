package app.absentmotion

import app.absentmotion.editor.endShifts
import app.absentmotion.editor.withClipEdgesAt
import app.absentmotion.editor.withEndsAt
import app.absentmotion.model.*
import org.junit.Assert.*
import org.junit.Test

class ClipTimingTest {
    private val video = """<shape id="5" startTime="0" endTime="3999" fillType="media" fillVideo="clip"/>"""

    private fun group(start: Int, end: Int, children: String = "", inner: String = "", retime: String = "off", out: Int = 0) =
        """<embedScene id="1" startTime="$start" endTime="$end">$children<scene width="100" height="100" fps="30" totalTime="3999" retime="$retime" retimeOut="$out">$inner</scene></embedScene>"""

    private fun scene(vararg layers: String) = Scene.parse("""<scene width="100" height="100" fps="30">${layers.joinToString("")}</scene>""")

    @Test fun splitAndDuplicateInsertDirectlyAboveTheSource() {
        val s = scene("""<shape id="1" startTime="0" endTime="3999"/>""", """<text id="2" startTime="0" endTime="3999"/>""")
        assertEquals(listOf(1L, 3L, 2L), s.withSplit(s.layer(1)!!, 60, 3)!!.layers.map { it.id })
        assertEquals(listOf(1L, 4L, 2L), s.addAbove(Layer(XmlNode("shape", mapOf("id" to "4"))), 1).layers.map { it.id })
        val clash = s.addAbove(Layer(XmlNode("shape", mapOf("id" to "2", "label" to "copy"))), 1).layers
        assertEquals(listOf(1L, 2L), listOf(clash[0].id, clash[2].id))
        assertEquals("copy", clash[1].label)
        assertNotEquals(2L, clash[1].id)
    }

    @Test fun splittingOrTrimmingAGroupCutsItsHeadInsteadOfRestartingIt() {
        val s = scene(group(0, 3999, inner = video))
        val split = s.withSplit(s.layer(1)!!, 60, 2)!!
        val second = split.layer(2)!!
        assertEquals(2000, second.startTime)
        assertEquals(1500.0, split.layer(1)!!.nestedTime(1500.0, 30).ms, 0.0)
        assertEquals(2500.0, second.nestedTime(2500.0, 30).ms, 0.0)
        assertEquals(2500.0, split.layerTracks().single { it.parents.single().first.id == 2L }.timeAt(2500.0, true)!!.ms, 0.0)
        val extended = second.trimmedTo(1000, second.endTime)
        assertEquals(1500.0, extended.nestedTime(1500.0, 30).ms, 0.0)
        assertNull(extended.trimmedTo(0, extended.endTime).node["inTime"])
    }

    @Test fun aSplitElementKeepsItsOutroWhereItWas() {
        val s = scene(group(0, 3999, retime = "freeze", out = 3000))
        val second = s.withSplit(s.layer(1)!!, 60, 2)!!.layer(2)!!
        for (t in listOf(2100.0, 2900.0, 3500.0, 3990.0)) assertEquals(s.layer(1)!!.nestedTime(t, 30).ms, second.nestedTime(t, 30).ms, 0.0)
    }

    @Test fun aGroupsTimeQuantizationStepsTheVideoInsideButNotItsSound() {
        val s = scene(group(0, 3999, children = """<effect id="absent.timequant"><property name="fps" value="5"/></effect>""", inner = video))
        val track = s.layerTracks().single()
        assertEquals(2200.0, track.timeAt(2300.0, true)!!.ms, 0.0)
        assertEquals(2300.0, track.timeAt(2300.0, true, quantize = false)!!.ms, 0.0)
    }

    @Test fun aTimeReverseEffectRemapsTheLayerClock() {
        fun layer(properties: String) = scene("""<shape id="5" startTime="0" endTime="3999" fillType="media" fillVideo="clip"><effect id="absent.timereverse">$properties</effect></shape>""").layer(5)!!
        val reverse = layer("""<property name="mode" value="1"/>""")
        assertEquals(listOf("absent.timereverse"), reverse.effects.map { it["id"] })
        assertEquals("1", reverse.effects.single().effectProperty("mode")?.valueAt(0f))
        assertEquals(2999.0, reverse.steppedMs(1000.0), 0.0)
        val freeze = layer("""<property name="mode" value="0"/><property name="freeze" value="0.25"/>""")
        assertEquals(999.75, freeze.steppedMs(1000.0), 0.0)
        val ping = layer("""<property name="mode" value="2"/>""")
        assertEquals(3999.0, ping.steppedMs(1999.5), 1e-6)
        assertEquals(1998.0, ping.steppedMs(3000.0), 1e-6)
        assertEquals(0.0, ping.steppedMs(3999.0), 1e-6)
        assertEquals(2000.0, ping.steppedMs(4999.0), 1e-6)
        val empty = scene()
        assertEquals(2_982_500L, reverse.videoTimeUs(1000, empty))
        assertEquals(1_982_500L, reverse.videoTimeUs(2000, empty))
        assertEquals(freeze.videoTimeUs(1000, empty), freeze.videoTimeUs(2000, empty))
        assertTrue(ping.videoTimeUs(1000, empty) in 2_031_498L..2_031_500L)
        assertTrue(ping.videoTimeUs(3000, empty) in 1_965_498L..1_965_500L)
    }

    @Test fun aKeyframedGroupSpeedUsesItsFirstKeyLikeTheEngine() {
        val s = scene(group(0, 3999, children = """<speedMap><kf t="0" v="2"/><kf t="1000000000" v="4"/></speedMap>"""))
        assertEquals(2000.0, s.layer(1)!!.nestedTime(1000.0, 30).ms, 0.0)
        assertEquals(30, Scene.parse("""<scene fps="29.97"/>""").fps)
    }

    @Test fun aGroupWithoutARetimeSettingIsOffLikeInTheEngine() {
        val s = scene("""<embedScene id="1" startTime="0" endTime="3999" speed="2"><scene width="100" height="100" fps="30" totalTime="999"/></embedScene>""")
        assertEquals("off", s.layer(1)!!.nested!!.retime)
        assertEquals(3000.0, s.layer(1)!!.nestedTime(1500.0, 30).ms, 0.0)
    }

    @Test fun aNegativeNestedLengthDoesNotCrash() {
        val s = Scene.parse("""<scene width="100" height="100" fps="30"><embedScene id="1" startTime="0" endTime="999"><scene totalTime="-5000" retime="freeze">
            <shape id="2" startTime="0" endTime="999" fillType="media" fillVideo="v"/></scene></embedScene></scene>""")
        assertEquals(1, s.layerTracks().size)
        assertEquals(16.0, s.layer(1)!!.nestedTime(500.0, 30).ms, 0.0)
    }

    @Test fun keyframesWinOverAStaticValueLikeInTheEngine() {
        val node = XmlNode.parse("""<rotation value="15"><kf t="0" v="30"/><kf t="1" v="45"/></rotation>""")
        assertEquals("30", node.valueAt(0f))
        assertEquals("45", node.valueAt(1f))
        assertEquals("15", XmlNode("rotation", mapOf("value" to "15")).valueAt(0.5f))
    }

    @Test fun selectedClipsEndAtThePlayheadLongerOnesTrimmedShorterOnesExtended() {
        val s = Scene.parse("""<scene width="100" height="100" fps="30"><media uri="v" duration="8000000"/>
            <shape id="1" startTime="0" endTime="4999"/><shape id="2" startTime="0" endTime="4999" fillType="media" fillVideo="v"/><shape id="3" startTime="0" endTime="9999"/></scene>""")
        val ten = s.withEndsAt(listOf(1, 2), 299, s.frameTime(299))
        assertEquals(listOf(s.frameEnd(299), 8000, 9999), listOf(1L, 2L, 3L).map { ten.layer(it)!!.endTime })
        val half = s.withEndsAt(listOf(1, 3), 149, s.frameTime(149))
        assertEquals(listOf(s.frameEnd(149), s.frameEnd(149)), listOf(1L, 3L).map { half.layer(it)!!.endTime })
        assertTrue(s.node === s.withEndsAt(listOf(1, 2), 149, s.frameTime(149)).node)
    }

    @Test fun trimEndCountsOnlyClipsWhoseEndReallyMoves() {
        val s = Scene.parse("""<scene width="100" height="100" fps="30"><media uri="v" duration="5000000"/>
            <shape id="1" startTime="0" endTime="5000" fillType="media" fillVideo="v" outTime="5000"/><shape id="2" startTime="0" endTime="4999"/></scene>""")
        assertEquals(listOf(0), s.endShifts(listOf(1), 240, s.frameTime(240)))
        assertEquals(listOf(0, s.frameEnd(240) - 4999), s.endShifts(listOf(1, 2), 240, s.frameTime(240)))
        assertEquals(listOf(s.frameEnd(60) - 5000), s.endShifts(listOf(1), 60, s.frameTime(60)))
    }

    @Test fun extendingToThePlayheadOnlyMovesEdgesOutwardAndStopsAtTheSourceEnd() {
        val s = Scene.parse("""<scene width="100" height="100" fps="30"><media uri="v" duration="5000000"/>
            <shape id="1" startTime="0" endTime="4999" fillType="media" fillVideo="v"/><shape id="2" startTime="6000" endTime="7999"/></scene>""")
        val starts = s.withClipEdgesAt(listOf(1, 2), 120, end = false, extend = true)
        assertEquals(0 to 4999, starts.layer(1)!!.let { it.startTime to it.endTime })
        assertEquals(4000 to 7999, starts.layer(2)!!.let { it.startTime to it.endTime })
        assertEquals(4999, s.withClipEdgesAt(listOf(1), 120, end = true, extend = true).layer(1)!!.endTime)
        val ends = s.withClipEdgesAt(listOf(1, 2), 240, end = true, extend = true)
        assertEquals(5000, ends.layer(1)!!.endTime)
        assertEquals("5000", ends.layer(1)!!.node["outTime"])
        assertEquals(8032, ends.layer(2)!!.endTime)
    }
}
