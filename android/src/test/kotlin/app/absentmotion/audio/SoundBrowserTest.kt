package app.absentmotion.audio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundBrowserTest {
    @Test fun groupedViewsUseTilesAndSongsUseRows() {
        assertFalse(SoundGroup.Songs.showsShelfGrid())
        for (group in listOf(SoundGroup.Albums, SoundGroup.Artists, SoundGroup.Folders)) {
            assertTrue(group.showsShelfGrid())
            assertFalse(group.showsShelfGrid(shelfOpen = true))
        }
    }

    @Test fun albumAndArtistUseTheSameAlbumCover() = runBlocking {
        val missing = "content://media/external/audio/albums/10"
        val available = "content://media/external/audio/albums/11"
        val first = DeviceAudio("song:1", "One", 1000, 1, album = "First", artist = "Artist", albumArtUri = missing)
        val second = first.copy(uri = "song:2", title = "Two")
        val third = first.copy(uri = "song:3", title = "Three", album = "Second", albumArtUri = available)
        val library = listOf(first, second, third)
        val fakeCover = Any()
        val tried = mutableListOf<SoundCoverSource>()
        val load: suspend (SoundCoverSource) -> Any? = { source ->
            tried += source
            fakeCover.takeIf { source.uri == available && source.albumArt }
        }
        val albums = library.shelves(SoundView(descending = false, group = SoundGroup.Albums))
        assertNull(albums.first().findCover(SoundGroup.Albums, load))
        assertEquals(fakeCover, albums.last().findCover(SoundGroup.Albums, load))
        assertEquals(listOf(missing, available), tried.map { it.uri })

        tried.clear()
        val artist = library.shelves(SoundView(descending = false, group = SoundGroup.Artists)).single()
        assertEquals(fakeCover, artist.findCover(SoundGroup.Artists, load))
        assertEquals(listOf(missing, available), tried.map { it.uri })

        val embedded = third.copy(uri = "file:///three.mp3", albumArtUri = null)
        val desktopAlbum = listOf(embedded).shelves(SoundView(group = SoundGroup.Albums)).single()
        assertEquals(fakeCover, desktopAlbum.findCover(SoundGroup.Albums) { source ->
            fakeCover.takeIf { source.uri == embedded.uri && !source.albumArt }
        })
    }
}
