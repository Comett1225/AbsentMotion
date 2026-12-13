package app.absentmotion.effects

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class PackSectionsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun effect(id: String, category: String, creator: String = "") =
        EffectDefinition(id = id, key = id.substringAfterLast('.'), name = id.substringAfterLast('.'), category = category, description = "", params = emptyList(), addedCreator = creator)

    private val builtIn = effect("absent.box", "3d")
    private val anvil = effect("user.toji.anvil", "3d", "toji")
    private val arrow = effect("user.toji.arrow", "3d", "toji")
    private val glow = effect("user.toji.glow", "blur", "toji")
    private val sway = effect("user.ultra.sway", "3d", "ultra")
    private val creators = mapOf("ultra" to listOf(sway), "toji" to listOf(anvil, arrow, glow))
    private val names = mapOf("toji" to "Toji Motion", "ultra" to "Ultra Motion")

    private fun prefs(): SharedPreferences {
        val saved = mutableMapOf<String, Set<String>>()
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putStringSet" -> { saved[args[0] as String] = (args[1] as Set<*>).filterIsInstance<String>().toSet(); proxy }
                "apply" -> null
                else -> error(method.name)
            }
        }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getStringSet" -> saved[args[0]] ?: args[1]
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    private fun EffectCatalog.sections(category: String, all: Boolean = false) =
        packSections(category, creators, { names.getValue(it) }, all).map { (key, effects) -> key to effects.map { it.id } }

    @Test fun packsJoinCategoriesOnlyWhenChosenInAStableOrder() {
        val store = AddedEffectStore(temp.root, prefs())
        val catalog = EffectCatalog(listOf(builtIn, anvil, arrow, glow, sway))
        assertTrue(catalog.sections("3d").isEmpty())
        assertEquals(listOf("toji" to listOf(anvil.id, arrow.id), "ultra" to listOf(sway.id)), catalog.sections("3d", all = true))

        val ultra = catalog.mergePacks(store, listOf("ultra"), true)
        assertEquals(listOf("ultra" to listOf(sway.id)), ultra.sections("3d"))
        assertTrue(ultra.sections("blur").isEmpty())

        val blur = ultra.mergePacks(store, listOf(EffectCatalog.mergedKey("toji", "blur")), true)
        assertEquals(listOf("toji" to listOf(glow.id)), blur.sections("blur"))
        assertEquals(listOf("ultra" to listOf(sway.id)), blur.sections("3d"))

        val single = blur.placeAddedEffect(store, arrow.id, true)
        assertEquals(listOf("toji" to listOf(arrow.id), "ultra" to listOf(sway.id)), single.sections("3d"))

        val reopened = EffectCatalog(listOf(builtIn, anvil, arrow, glow, sway), shownAddedEffects = store.shownEffects, mergedPacks = store.mergedPacks)
        assertEquals(single.sections("3d"), reopened.sections("3d"))
        assertEquals(single.sections("blur"), reopened.sections("blur"))

        val off = reopened.mergePacks(store, listOf("ultra"), false).placeAddedEffect(store, arrow.id, false)
        assertTrue(off.sections("3d").isEmpty())
        assertEquals(listOf("toji" to listOf(glow.id)), off.sections("blur"))
    }
}
