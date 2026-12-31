package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.effects.AddedEffectPictureRef
import app.absentmotion.effects.AddedEffectPreview
import app.absentmotion.effects.MemoryProfile
import app.absentmotion.effects.readAddedEffects
import app.absentmotion.effects.withMissingPictures
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.CommunityItem
import app.absentmotion.library.CommunityKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AddedEffectPicturesTest {
    @Test fun everyEffectOfAPackGetsAPictureOnLowMemoryAlsoWhenItsThumbnailIsMissing() {
        val work = Files.createTempDirectory("pictures").toFile()
        val effects = (1..10).map {
            val json = """{"id":"pack$it","name":"Pack $it","author":"Test","category":"color","params":[],"sksl":"uniform shader image; half4 main(float2 p) { return image.eval(p); }"}"""
            readAddedEffects("pack$it.json", json.byteInputStream(), work).single()
        }
        val settings = AppSettings(Desk.context)
        val before = settings.memoryProfile
        settings.memoryProfile = MemoryProfile.Low
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            runBlocking {
                withTimeout(60_000) {
                    val both = List(2) { async { engine.previewAddedEffects(Desk.context, effects) } }.awaitAll()
                    for (previews in both) assertEquals(10, previews.count { it.picture != null })
                    val item = CommunityItem(CommunityKind.Effect, "pack", "Pack", "test", "", emptyList(), "", "effects/pack/pack.abmfx", 1, "0".repeat(64))
                    val ref = AddedEffectPictureRef(item, "effects/pack/thumb.webp", null)
                    val kept = File(work, "kept.webp").apply { writeBytes(byteArrayOf(1)) }
                    val filled = listOf(
                        AddedEffectPreview(effects[0], true, null, pictureRef = ref),
                        AddedEffectPreview(effects[1], true, null, pictureRef = ref, pictureFile = kept),
                    ).withMissingPictures { engine.previewAddedEffects(Desk.context, it) }
                    assertTrue(filled[0].picture != null)
                    assertNull(filled[1].picture)
                }
            }
        } finally {
            engine.close()
            settings.memoryProfile = before
            work.deleteRecursively()
        }
    }
}
