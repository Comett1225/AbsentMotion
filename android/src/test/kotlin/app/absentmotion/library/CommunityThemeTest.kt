package app.absentmotion.library

import app.absentmotion.ui.theme.ThemeError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityThemeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun themeEntriesNeedAJsonFileInTheirFolderAndASmallSize() {
        val sha = "b".repeat(64)
        fun item(name: String, file: String, bytes: Long = 900) =
            """{"kind":"theme","name":"$name","title":"$name","creator":"Someone","added":"2026-12-13T12:00:00Z","file":"$file","bytes":$bytes,"sha256":"$sha"}"""
        val index = parseCommunityIndex("""{"format":"absentmotion-community","version":2,"items":[
            ${item("night-sky", "themes/night-sky/night-sky.json")},
            ${item("wrong-type", "themes/wrong-type/wrong-type.xml")},
            ${item("outside", "themes/other/outside.json")},
            ${item("too-big", "themes/too-big/too-big.json", 64L * 1024 + 1)}
        ]}""", 100)
        assertEquals(listOf("night-sky"), index.items.map { it.name })
        assertEquals(CommunityKind.Theme, index.items.single().kind)
        assertEquals("Someone", index.items.single().creator)
    }

    @Test fun onlyRealThemeFilesAreApplied() {
        val good = temp.newFile("good.json").apply { writeText("""{"name": "Night", "Accent": "#FF8800", "TopBar": "#101820"}""") }
        assertEquals(good.readText(), communityThemeText(good))
        assertThrows(ThemeError::class.java) { communityThemeText(temp.newFile("colour.json").apply { writeText("""{"Accent": "orange"}""") }) }
        assertThrows(ThemeError::class.java) { communityThemeText(temp.newFile("empty.json").apply { writeText("""{"name": "Nothing"}""") }) }
        assertThrows(ThemeError::class.java) { communityThemeText(temp.newFile("text.json").apply { writeText("not json") }) }
        assertThrows(CommunityDamagedException::class.java) { communityThemeText(temp.newFile("big.json").apply { writeText(" ".repeat(64 * 1024 + 1)) }) }
    }
}
