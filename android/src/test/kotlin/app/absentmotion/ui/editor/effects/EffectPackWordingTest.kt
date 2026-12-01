package app.absentmotion.ui.editor.effects

import app.absentmotion.R
import app.absentmotion.effects.EffectDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EffectPackWordingTest {
    private fun added(id: String, picture: String?) =
        EffectDefinition("user.toji-motion.$id", "toji-motion.$id", id, "color", "", emptyList(), null, false, addedPicture = picture)

    @Test fun oneEffectIsAnEffectAndSeveralAreAPack() {
        assertEquals(R.string.added_effect_question, addedEffectQuestion(1))
        assertEquals(R.string.added_effect_pack_question, addedEffectQuestion(2))
        assertEquals(R.string.added_effect_pack_question, addedEffectQuestion(272))
    }

    @Test fun aCreatorTileShowsThePackCoverWhenItIsInstalled() {
        val effects = listOf(added("2d-grass", "grass.webp"), added("2d-tunnel", "tunnel.webp"), added("bloom", null))
        assertEquals("tunnel.webp", creatorPicture(effects, setOf("user.toji-motion.2d-tunnel")))
        assertEquals("grass.webp", creatorPicture(effects, setOf("user.toji-motion.bloom")))
        assertEquals("grass.webp", creatorPicture(effects, emptySet()))
        assertNull(creatorPicture(listOf(added("bloom", null)), emptySet()))
    }
}
