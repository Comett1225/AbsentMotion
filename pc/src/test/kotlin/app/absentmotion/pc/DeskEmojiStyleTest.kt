package app.absentmotion.pc

import android.content.Context
import android.content.Desk
import android.content.SharedPreferences
import app.absentmotion.fonts.EmojiStyle
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.emojiIdentity
import app.absentmotion.fonts.emojiPaths
import app.absentmotion.fonts.migrateEmojiStyle
import app.absentmotion.fonts.prepareText
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeskEmojiStyleTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun migratesLegacyBooleanAndPrefersExplicitEmojiStyle() {
        val prefs = SharedPreferences.named("emoji-migrate-${System.nanoTime()}")
        try {
            prefs.edit().putBoolean(FontLibrary.ANDROID_EMOJI, true).apply()
            assertEquals(EmojiStyle.Android, migrateEmojiStyle(prefs))
            assertEquals("android", prefs.getString(FontLibrary.EMOJI_STYLE, null))

            prefs.edit().putString(FontLibrary.EMOJI_STYLE, "custom").putBoolean(FontLibrary.ANDROID_EMOJI, false).apply()
            assertEquals(EmojiStyle.Custom, migrateEmojiStyle(prefs))
        } finally {
            prefs.edit().remove(FontLibrary.ANDROID_EMOJI).remove(FontLibrary.EMOJI_STYLE).apply()
        }
    }

    @Test fun emojiPathsUsesCustomFontAndFallsBackToSystemWhenInvalid() {
        val dir = temp.newFolder("emoji")
        val noto = File(File("..").canonicalFile, "shared/assets/emoji/NotoColorEmoji.ttf")
        val system = File(dir, "system.ttf").apply { writeBytes(noto.readBytes()) }
        val custom = File(dir, "custom.ttf").apply { writeBytes(noto.readBytes()) }
        val invalid = File(dir, "bad.ttf").apply { writeText("corrupt") }

        assertEquals(custom.absolutePath to null, emojiPaths(EmojiStyle.Custom, custom, system))
        assertEquals(emojiPaths(EmojiStyle.System, null, system), emojiPaths(EmojiStyle.Custom, null, system))
        assertEquals(emojiPaths(EmojiStyle.System, null, system), emojiPaths(EmojiStyle.Custom, File(dir, "missing.ttf"), system))
        assertEquals(emojiPaths(EmojiStyle.System, null, system), emojiPaths(EmojiStyle.Custom, invalid, system))
    }

    @Test fun prepareTextAndIdentityReflectCustomEmojiAndFallback() {
        val context = Desk.context
        val library = FontLibrary(context)
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val dir = File(context.filesDir, FontLibrary.CUSTOM_EMOJI_DIR).apply { mkdirs() }
        val noto = File(File("..").canonicalFile, "shared/assets/emoji/NotoColorEmoji.ttf")
        val custom = File(dir, "custom-test-${System.nanoTime()}.ttf").apply { writeBytes(noto.readBytes()) }
        val xml = """<scene width="540" height="270" fps="30" totalTime="1000"><text id="1" startTime="0" endTime="999" size="40" font="googlefonts?name=Roboto&amp;weight=400" wrapWidth="500" align="center"><content>Hi 😀</content></text></scene>"""

        val savedStyle = prefs.getString(FontLibrary.EMOJI_STYLE, null)
        val savedFile = prefs.getString(FontLibrary.CUSTOM_EMOJI_FILE, null)
        val savedAndroid = prefs.getBoolean(FontLibrary.ANDROID_EMOJI, false)
        try {
            prefs.edit()
                .putString(FontLibrary.EMOJI_STYLE, EmojiStyle.Custom.id)
                .putString(FontLibrary.CUSTOM_EMOJI_FILE, custom.name)
                .putBoolean(FontLibrary.ANDROID_EMOJI, false)
                .apply()

            val customId = library.emojiIdentity()
            assertTrue(customId.startsWith("custom:${custom.name}:"))
            val text = Scene.parse(library.prepareText(xml)).node.children.first { it.name == "text" }
            assertEquals(custom.absolutePath, text["_emoji"])
            assertNull(text["_emojiFlags"])

            custom.delete()
            assertEquals("system", library.emojiIdentity())
            assertNotEquals(customId, emojiIdentity(EmojiStyle.Custom, custom.name, dir))
            val fallbackText = Scene.parse(library.prepareText(xml)).node.children.first { it.name == "text" }
            val (expectedSystem, _) = emojiPaths(EmojiStyle.System, null)
            assertEquals(expectedSystem, fallbackText["_emoji"])
        } finally {
            custom.delete()
            prefs.edit().apply {
                if (savedStyle == null) remove(FontLibrary.EMOJI_STYLE) else putString(FontLibrary.EMOJI_STYLE, savedStyle)
                if (savedFile == null) remove(FontLibrary.CUSTOM_EMOJI_FILE) else putString(FontLibrary.CUSTOM_EMOJI_FILE, savedFile)
                putBoolean(FontLibrary.ANDROID_EMOJI, savedAndroid)
            }.apply()
        }
    }
}
