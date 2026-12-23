package app.absentmotion.fonts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaFontParseTest {
    private val html = String(javaClass.getResourceAsStream("/dafont-search.html")!!.readBytes(), Charsets.ISO_8859_1)

    @Test
    fun readsResultsAndSkipsBrokenBlocks() {
        val page = parseDaFont(html, 1)
        assertEquals(listOf("gothic", "gothica_2", "gothic1"), page.items.map { it.slug })
        assertEquals(listOf("Gothic", "Gothica", "Gothic 1"), page.items.map { it.name })
        assertEquals(listOf("Glyphstyle", "Wojciech Kalinowski", ""), page.items.map { it.author })
        assertEquals(listOf("Free for personal use", "Public domain / GPL / OFL", ""), page.items.map { it.licence })
        assertEquals("https://www.dafont.com/img/preview/g/o/gothic0.png", page.items[0].preview)
        assertTrue(page.more)
        assertFalse(parseDaFont(html, 2).more)
    }

    @Test
    fun changedLayoutGivesNothing() {
        val page = parseDaFont("<html><body>new layout</body></html>", 1)
        assertTrue(page.items.isEmpty())
        assertFalse(page.more)
    }

    @Test
    fun pageUrls() {
        assertEquals("https://www.dafont.com/search.php?q=old+english&page=3", daFontPageUrl(" old english ", 3))
        assertEquals("https://www.dafont.com/top.php", daFontPageUrl(null, 1))
        assertEquals("https://www.dafont.com/top.php?page=2", daFontPageUrl("", 2))
    }

    @Test
    fun topListDropsRankAndReadsWindows1252() {
        val html = "<div class=\"lv1left dfbg\"><b>4.</b> <a href=\"tokyo-matcha.font\"><strong>Tokyo Matcha</strong></a>  by <a href=\"k.d1\">Khurasan\u0099</a></div>" +
            "<a class=\"dl\" href=\"//dl.dafont.com/dl/?f=tokyo_matcha\">Download</a>"
        val bytes = html.toByteArray(Charsets.ISO_8859_1)
        val item = parseDaFont(windows1252(bytes), 1).items.single()
        assertEquals("Tokyo Matcha", item.name)
        assertEquals("Khurasan\u2122", item.author)
    }
}
