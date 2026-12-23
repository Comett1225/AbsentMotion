package app.absentmotion.editor

import app.absentmotion.effects.EffectCatalog
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.content
import app.absentmotion.model.effects
import app.absentmotion.model.font
import app.absentmotion.model.keyframes
import app.absentmotion.model.withAnimation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectiveStyleTest {
    private val custom = "added.sample.glow"
    private val catalog = EffectCatalog(listOf(
        EffectDefinition("absent.blur", "blur", "Blur", "blur", "", emptyList()),
        EffectDefinition(custom, "glow", "Custom Glow", "blur", "", emptyList()),
    ))
    private val easing = "cubicBezier 0.7 0.0 0.3 1.0"

    @After fun clearClipboard() { StyleClipboard.clear() }

    private fun layer(
        tag: String = "shape",
        id: Long = 1,
        start: Int = 0,
        end: Int = 2000,
        attrs: Map<String, String> = emptyMap(),
        vararg children: XmlNode,
    ) = Layer(XmlNode(tag, mapOf("id" to "$id", "startTime" to "$start", "endTime" to "$end",
        "label" to "Layer $id", "fillType" to "color") + attrs, children.toList()))

    private fun scene(vararg layers: Layer, fps: Int = 30) =
        layers.fold(Scene.create("test", 320, 240, fps, 0)) { acc, next -> acc.add(next) }

    private fun track(name: String, value: String) = XmlNode(name, mapOf("value" to value))
    private fun fx(id: String, vararg children: XmlNode) = XmlNode("effect", mapOf("id" to id, "hidden" to "true"), children.toList())
    private fun transform(vararg children: XmlNode) = XmlNode("transform", children = children.toList())
    private fun key(time: String, value: String) = XmlNode("kf", mapOf("t" to time, "v" to value, "e" to easing, "path" to "12,50"))
    private fun keys(name: String, vararg keys: XmlNode) = XmlNode(name, children = keys.toList())

    @Test fun alightPartsOrderAndDefaultsMatchAlightMotion() {
        assertEquals(
            listOf(
                StylePart.ColorFill,
                StylePart.BorderShadow,
                StylePart.Blending,
                StylePart.Transform,
                StylePart.Text,
                StylePart.Effects,
                StylePart.Speed,
            ),
            AlightStyleParts,
        )
        val shape = StyleSnapshot.capture(layer(), emptyList())
        assertFalse(shape.isOffered(StylePart.Text))
        assertFalse(shape.hasMotions)
        assertTrue(StylePart.Text !in shape.defaultSelection())
        for (part in AlightStyleParts - StylePart.Text) {
            assertTrue(part.name, shape.isOffered(part))
            assertTrue(part.name, part in shape.defaultSelection())
        }
        val text = StyleSnapshot.capture(layer("text"), emptyList())
        assertTrue(text.isOffered(StylePart.Text))
        assertTrue(StylePart.Text in text.defaultSelection())
        val animated = scene(layer()).withAnimation(1, MotionSlot.In, "fade", 300).layer(1)!!
        assertTrue(StyleSnapshot.capture(animated, emptyList()).hasMotions)
    }

    @Test fun clipboardSelectionPersistsAcrossTogglesAndResetsOnNewCopy() {
        StyleClipboard.capture(layer(id = 1), emptyList())
        assertTrue(StylePart.Effects in StyleClipboard.activeSelection())
        StyleClipboard.toggle(StylePart.Effects)
        StyleClipboard.toggle(StylePart.Text)
        assertFalse(StylePart.Effects in StyleClipboard.activeSelection())
        assertFalse(StylePart.Text in StyleClipboard.selection)
        StyleClipboard.capture(layer("text", id = 2), emptyList())
        assertTrue(StylePart.Effects in StyleClipboard.activeSelection())
        assertTrue(StylePart.Text in StyleClipboard.activeSelection())
    }

    @Test fun fullPastePreservesLayerIdentityAndStructuralAttributes() {
        val source = layer(
            id = 2,
            attrs = mapOf("blending" to "screen"),
            children = arrayOf(track("fillColor", "#ffaa0000"), transform(track("opacity", "0.5"), track("scale", "2,3")), fx(custom)),
        )
        val destination = layer(
            start = 500,
            end = 3300,
            attrs = mapOf("parent" to "99", "tag" to "violet"),
            children = arrayOf(transform(track("rotation", "30"))),
        )
        val unchanged = layer(id = 3, children = arrayOf(track("fillColor", "#ff0044aa")))
        val before = scene(destination, unchanged)
        val result = StyleSnapshot.capture(source, emptyList()).apply(before, setOf(1L), 0, StyleAll, catalog)
        val pasted = result.scene.layer(1)!!
        assertEquals(1, result.layers)
        assertEquals(listOf(1L, 3L), result.scene.layers.map { it.id })
        assertSame(before.layer(3)!!.node, result.scene.layer(3)!!.node)
        for (name in listOf("id", "label", "startTime", "endTime", "parent", "tag")) assertEquals(destination.node[name], pasted.node[name])
        assertEquals("screen", pasted.node["blending"])
        assertEquals("#ffaa0000", pasted.node.child("fillColor")?.get("value"))
        assertEquals(listOf(custom), pasted.effects.map { it["id"] })
        assertEquals("2,3", pasted.node.child("transform")?.child("scale")?.get("value"))
        assertEquals("0.5", pasted.node.child("transform")?.child("opacity")?.get("value"))
    }

    @Test fun editTextCopiesTypographyWithoutChangingContentOrNonTextTargets() {
        val source = layer(
            "text",
            9,
            attrs = mapOf("font" to "Imported Face", "align" to "center", "size" to "42", "wrapWidth" to "320"),
            children = arrayOf(
                XmlNode("content", text = "Source text"),
                XmlNode("property", mapOf("name" to "fontAxis.wght", "type" to "float", "value" to "700")),
            ),
        )
        val text = layer("text", 1, attrs = mapOf("font" to "Default"), children = arrayOf(XmlNode("content", text = "Destination text")))
        val shape = layer("shape", 2)
        val locked = layer("text", 3, attrs = mapOf("lock" to "all"))
        val before = scene(text, shape, locked)
        val result = StyleSnapshot.capture(source, emptyList()).apply(before, setOf(1L, 2L, 3L), 0, setOf(StylePart.Text), catalog)
        assertEquals(1, result.layers)
        assertEquals(2, result.skipped)
        assertEquals("Destination text", result.scene.layer(1)!!.content)
        assertEquals("Imported Face", result.scene.layer(1)!!.font)
        assertEquals("center", result.scene.layer(1)!!.node["align"])
        assertEquals("42", result.scene.layer(1)!!.node["size"])
        assertEquals("320", result.scene.layer(1)!!.node["wrapWidth"])
        assertEquals("700", result.scene.layer(1)!!.node.children.single { it["name"] == "fontAxis.wght" }["value"])
        assertSame(before.layer(2)!!.node, result.scene.layer(2)!!.node)
        assertSame(before.layer(3)!!.node, result.scene.layer(3)!!.node)
        val fontSkipped = StyleSnapshot.capture(source, emptyList()).apply(before, setOf(1L), 0, setOf(StylePart.Text), catalog, fontMissing = true)
        assertEquals("Default", fontSkipped.scene.layer(1)!!.font)
        assertEquals("42", fontSkipped.scene.layer(1)!!.node["size"])
    }

    @Test fun speedShiftsKeyframesOntoTargetTrimWithoutReplacingVideoOrGain() {
        val speed = keys("speedMap", key("100000000", "1"), key("600000000", "0.5"))
        val remap = keys("timeRemap", key("0", "0"), key("1", "0.8"))
        val source = layer(
            attrs = mapOf("fillType" to "media", "fillVideo" to "source.mp4", "inTime" to "100", "loop" to "true"),
            children = arrayOf(speed, remap, track("gain", "0.2")),
        )
        val destination = layer(
            attrs = mapOf("fillType" to "media", "fillVideo" to "destination.mp4", "inTime" to "300", "outTime" to "3000"),
            children = arrayOf(track("gain", "0.9")),
        )
        val snapshot = StyleSnapshot.capture(source, emptyList())
        val result = snapshot.apply(scene(destination), setOf(1L), 0, setOf(StylePart.Speed), catalog).scene.layer(1)!!
        assertEquals("destination.mp4", result.mediaFill!!.uri)
        assertEquals("300", result.node["inTime"])
        assertEquals("3000", result.node["outTime"])
        assertEquals("true", result.node["loop"])
        assertEquals("0.9", result.node.child("gain")?.get("value"))
        assertEquals(listOf(300_000_000f, 800_000_000f), result.node.child("speedMap")!!.keyframes.map { it.t })
        assertEquals(listOf(0f, 0.8f), result.node.child("timeRemap")!!.keyframes.map { it.v.toFloat() })
        assertFalse(snapshot.uris.contains("source.mp4"))
    }

    @Test fun clipboardIsIndependentOfSourceDeletionAndStripsLinks() {
        val original = Scene.parse(
            """<scene width="320" height="240" fps="24"><shape id="9" startTime="0" endTime="1000" fillType="color"><fillColor value="#ff880000"/><transform><rotation value="35"/></transform></shape></scene>"""
        )
        val linked = layer(
            id = 9,
            children = arrayOf(
                track("fillColor", "#ff880000"),
                transform(
                    XmlNode("scale", children = listOf(XmlNode("valueLink", mapOf("layer" to "8", "source" to "scale", "component" to "0")))),
                    track("rotation", "35"),
                ),
            ),
        )
        val clipboard = StyleSnapshot.capture(linked, original.media)
        assertNull(original.remove(9).layer(9))
        val target = scene(layer(), fps = 48)
        val pasted = clipboard.apply(target, setOf(1L), 0, setOf(StylePart.ColorFill, StylePart.Transform), catalog).scene.layer(1)!!
        assertEquals("#ff880000", pasted.node.child("fillColor")?.get("value"))
        assertNull(pasted.node.child("transform")?.child("scale"))
        assertEquals("35", pasted.node.child("transform")?.child("rotation")?.get("value"))
    }

    @Test fun effectsPreserveHiddenAndCurvesAttachMediaAndSkipUnavailable() {
        val uri = "content://effect-sound"
        val effect = fx(custom, keys("amount", key("0.3", "20"))).with("src", uri)
        val source = layer(children = arrayOf(effect))
        val target = scene(layer(children = arrayOf(fx("absent.blur"))))
        val media = MediaDeclaration(XmlNode("media", mapOf("uri" to uri, "filename" to "sample.wav")))
        val withMedia = StyleSnapshot.capture(source, listOf(media))
        val result = withMedia.apply(target, setOf(1L), 0, setOf(StylePart.Effects), catalog).scene
        assertEquals(setOf(uri), withMedia.uris)
        assertEquals("sample.wav", result.media(uri)?.filename)
        val pastedFx = result.layer(1)!!.effects.single()
        assertEquals(custom, pastedFx["id"])
        assertEquals("true", pastedFx["hidden"])
        assertEquals(easing, pastedFx.child("amount")!!.children.first()["e"])
        val missingMedia = StyleSnapshot.capture(source, emptyList()).apply(target, setOf(1L), 0, setOf(StylePart.Effects), catalog).scene
        assertEquals(listOf("absent.blur"), missingMedia.layer(1)!!.effects.map { it["id"] })
        val missingCatalog = withMedia.apply(target, setOf(1L), 0, setOf(StylePart.Effects), EffectCatalog()).scene
        assertEquals(listOf("absent.blur"), missingCatalog.layer(1)!!.effects.map { it["id"] })
    }

    @Test fun groupLockSkipsTargetsAndBatchUsesOneHistoryEntry() {
        val position = keys("location", *(0..120).map { key((it / 120.0).toString(), "$it,40,0") }.toTypedArray())
        val source = layer(id = 100, children = arrayOf(transform(position), fx(custom)))
        val before = scene(*(1L..64L).map { layer(id = it) }.toTypedArray())
        val clipboard = StyleSnapshot.capture(source, emptyList())
        val locked = clipboard.apply(before, setOf(1L, 2L), 0, setOf(StylePart.Effects), catalog, groupLocked = true)
        assertEquals(0, locked.layers)
        assertEquals(2, locked.skipped)
        assertNotNull(locked.notes.singleOrNull())
        val result = clipboard.apply(before, (1L..64L).toSet(), 0, setOf(StylePart.Transform, StylePart.Effects), catalog)
        assertEquals(64, result.layers)
        assertEquals(121, result.scene.layer(64)!!.node.child("transform")!!.child("location")!!.children.size)
        var current = before
        val history = EditHistory({ current }) { next, _ -> current = next }
        history.edit(null, result.scene)
        history.undo()
        assertSame(before.node, current.node)
        assertFalse(history.canUndo)
        history.redo()
        assertSame(result.scene.node, current.node)
    }
}
