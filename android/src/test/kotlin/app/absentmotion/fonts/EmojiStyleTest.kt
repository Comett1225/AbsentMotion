package app.absentmotion.fonts

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class EmojiStyleTest {
    @get:Rule val temp = TemporaryFolder()

    private class MemoryPrefs(initial: Map<String, Any?> = emptyMap()) {
        val data = initial.toMutableMap()
        val prefs: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> data[args[0] as String] as? String ?: args[1] as? String
                "getBoolean" -> data[args[0] as String] as? Boolean ?: args[1] as Boolean
                "contains" -> data.containsKey(args[0] as String)
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences

        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private val editor: SharedPreferences.Editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> { pending[args[0] as String] = args[1]; removals.remove(args[0]); proxy }
                "putBoolean" -> { pending[args[0] as String] = args[1]; removals.remove(args[0]); proxy }
                "remove" -> { removals.add(args[0] as String); pending.remove(args[0]); proxy }
                "apply", "commit" -> {
                    removals.forEach { data.remove(it) }
                    removals.clear()
                    data.putAll(pending)
                    pending.clear()
                    if (method.name == "commit") true else Unit
                }
                else -> proxy
            }
        } as SharedPreferences.Editor
    }

    private fun sfntBytes(tables: List<String> = listOf("cmap", "head", "maxp", "COLR")): ByteArray {
        val header = 12 + tables.size * 16
        val buf = ByteBuffer.allocate(header + tables.size * 4)
        buf.putInt(0x00010000).putShort(tables.size.toShort()).putShort(0).putShort(0).putShort(0)
        tables.forEachIndexed { index, tag ->
            buf.put(tag.toByteArray(Charsets.ISO_8859_1))
            buf.putInt(0).putInt(header + index * 4).putInt(4)
        }
        return buf.array()
    }

    @Test fun migratesLegacyBooleanWithoutLosingChoice() {
        val unset = MemoryPrefs()
        assertEquals(EmojiStyle.System, migrateEmojiStyle(unset.prefs))
        assertNull(unset.data[FontLibrary.EMOJI_STYLE])

        val androidLegacy = MemoryPrefs(mapOf(FontLibrary.ANDROID_EMOJI to true))
        assertEquals(EmojiStyle.Android, migrateEmojiStyle(androidLegacy.prefs))
        assertEquals("android", androidLegacy.data[FontLibrary.EMOJI_STYLE])

        val systemLegacy = MemoryPrefs(mapOf(FontLibrary.ANDROID_EMOJI to false))
        assertEquals(EmojiStyle.System, migrateEmojiStyle(systemLegacy.prefs))
        assertEquals("system", systemLegacy.data[FontLibrary.EMOJI_STYLE])

        val customWins = MemoryPrefs(mapOf(FontLibrary.ANDROID_EMOJI to true, FontLibrary.EMOJI_STYLE to "custom"))
        assertEquals(EmojiStyle.Custom, migrateEmojiStyle(customWins.prefs))
        assertEquals("custom", customWins.data[FontLibrary.EMOJI_STYLE])

        val invalidStored = MemoryPrefs(mapOf(FontLibrary.ANDROID_EMOJI to true, FontLibrary.EMOJI_STYLE to "broken"))
        assertEquals(EmojiStyle.Android, migrateEmojiStyle(invalidStored.prefs))
        assertEquals("android", invalidStored.data[FontLibrary.EMOJI_STYLE])
    }

    @Test fun fallsBackToSystemWhenCustomFontMissingEmptyOrInvalid() {
        val dir = temp.newFolder("emoji")
        assertEquals(EmojiStyle.System to null, emojiSelection(EmojiStyle.Custom, null, dir))
        assertEquals("system", emojiIdentity(EmojiStyle.Custom, null, dir))

        assertEquals(EmojiStyle.System to null, emojiSelection(EmojiStyle.Custom, "missing.ttf", dir))
        assertEquals("system", emojiIdentity(EmojiStyle.Custom, "missing.ttf", dir))

        val empty = File(dir, "empty.ttf").apply { writeBytes(ByteArray(0)) }
        assertNull(resolveCustomEmojiFile(dir, empty.name))
        assertEquals(EmojiStyle.System to null, emojiSelection(EmojiStyle.Custom, empty.name, dir))

        val garbage = File(dir, "garbage.ttf").apply { writeText("not a font file at all") }
        assertNull(resolveCustomEmojiFile(dir, garbage.name))
        assertEquals("system", emojiIdentity(EmojiStyle.Custom, garbage.name, dir))

        val fakeHeader = File(dir, "fake.ttf").apply { writeBytes(byteArrayOf(0, 1, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)) }
        assertNull(resolveCustomEmojiFile(dir, fakeHeader.name))
        assertEquals(EmojiStyle.System to null, emojiSelection(EmojiStyle.Custom, fakeHeader.name, dir))

        val outside = File(temp.root, "outside.ttf").apply { writeBytes(sfntBytes()) }
        assertTrue(outside.isFile)
        assertNull(resolveCustomEmojiFile(dir, "../outside.ttf"))
        assertEquals("system", emojiIdentity(EmojiStyle.Custom, "../outside.ttf", dir))
    }

    @Test fun validCustomFontResolvesAndChangesIdentity() {
        val dir = temp.newFolder("emoji-valid")
        val first = File(dir, "custom-1.ttf").apply { writeBytes(sfntBytes()); setLastModified(1000L) }
        val second = File(dir, "custom-2.ttf").apply { writeBytes(sfntBytes()); setLastModified(1000L) }

        assertEquals(EmojiStyle.Custom to first, emojiSelection(EmojiStyle.Custom, first.name, dir))
        val id1 = emojiIdentity(EmojiStyle.Custom, first.name, dir)
        val id2 = emojiIdentity(EmojiStyle.Custom, second.name, dir)
        assertTrue(id1.startsWith("custom:${first.name}:"))
        assertNotEquals(id1, id2)
        assertNotEquals("system", id1)
        assertNotEquals("android", id1)

        first.setLastModified(2000L)
        assertNotEquals(id1, emojiIdentity(EmojiStyle.Custom, first.name, dir))
    }

    @Test fun pureColrTablePassesValidationCheck() {
        val colr = sfntBytes(listOf("cmap", "head", "maxp", "COLR"))
        val (checked, kind) = checkedFont(colr)
        assertEquals(FontKind.Ttf, kind)
        assertTrue(checked.isNotEmpty())
    }
}
