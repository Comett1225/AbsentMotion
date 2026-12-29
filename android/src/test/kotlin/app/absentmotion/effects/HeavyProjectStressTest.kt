package app.absentmotion.effects

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HeavyProjectStressTest {
    private val catalog = EffectCatalog.parse { File("../shared/assets/effects", it).inputStream() }

    private fun heavyScene(layers: Int, effects: List<EffectDefinition>): String {
        val effectXml = effects.joinToString("") { it.instance().toXml().substringAfter("?>") }
        return buildString {
            append("""<scene width="720" height="1280" fps="60" totalTime="143000">""")
            repeat(layers) { i ->
                val x = (i % 12) * 60 + 30
                val y = ((i / 12) % 20) * 64 + 32
                append("""<shape id="${i + 1}" startTime="0" endTime="143000" s=".rect"><transform><location value="$x,$y,0"/></transform><property name="size" type="vec2" value="50,50"/>""")
                append(effectXml)
                append("</shape>")
            }
            append("</scene>")
        }
    }

    @Test fun aVeryHeavyProjectParsesAndListsItsEffects() {
        val effects = catalog.definitions.filter { it.category in setOf("move", "color", "distort", "blur") }.take(4)
        assertTrue(effects.isNotEmpty())
        val layers = 400
        val xml = heavyScene(layers, effects)
        val started = System.nanoTime()
        val scene = Scene.parse(xml)
        val used = usedEffectIds(scene.node)
        val missing = scene.missingAddedEffects(catalog)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(layers, scene.layers.size)
        assertEquals(effects.map { it.id }.toSet(), used)
        assertTrue(missing.isEmpty())
        assertTrue("parsed $layers layers with ${layers * effects.size} effects in ${elapsedMs}ms", elapsedMs < 20_000)
    }

    @Test fun categoryListingsAreComputedOnceAndStayConstantTimeUnderHeavyBrowsing() {
        val first = catalog.listed("move")
        assertSame(first, catalog.listed("move"))
        assertSame(catalog.listed(null), catalog.listed(null))
        assertSame(catalog.listed(AddedEffectCategory), catalog.listed(AddedEffectCategory))
        for (category in catalog.categories.map { it.first }) {
            assertSame(category, catalog.listed(category), catalog.listed(category))
        }
        val started = System.nanoTime()
        repeat(2000) {
            for (category in EffectCatalog.Categories.keys) catalog.listed(category)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("cached listings took ${elapsedMs}ms", elapsedMs < 10_000)
    }
}
