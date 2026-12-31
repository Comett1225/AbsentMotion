package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.effects.AddedEffectPictureRef
import app.absentmotion.effects.AddedEffectPreview
import app.absentmotion.effects.MemoryProfile
import app.absentmotion.effects.readAddedEffects
import app.absentmotion.effects.withMissingPictures
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.CommunityFeed
import app.absentmotion.library.CommunityItem
import app.absentmotion.library.CommunityKind
import app.absentmotion.ui.editor.effects.AddedEffectImport
import app.absentmotion.ui.home.LocalCommunity
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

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

    @Test fun addingAPackShowsHowFarItIsAndCancelLeavesEverythingListed() {
        val work = Files.createTempDirectory("progress").toFile()
        val effects = (1..3).map {
            val json = """{"id":"wait$it","name":"Wait $it","author":"Test","category":"color","params":[],"sksl":"uniform shader image; half4 main(float2 p) { return image.eval(p); }"}"""
            readAddedEffects("wait$it.json", json.byteInputStream(), work).single()
        }
        val webp = Surface.makeRasterN32Premul(8, 8).run { requireNotNull(makeImageSnapshot().encodeToData(EncodedImageFormat.WEBP, 80)).bytes }
        val asked = Collections.synchronizedList(mutableListOf<String>())
        val answer = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val threads = Executors.newCachedThreadPool()
        server.executor = threads
        server.createContext("/") { ex ->
            asked += ex.requestURI.path
            if (!ex.requestURI.path.endsWith("/0.webp")) answer.await()
            runCatching {
                ex.sendResponseHeaders(200, webp.size.toLong())
                ex.responseBody.use { it.write(webp) }
            }
        }
        server.start()
        val before = CommunityFeed.source
        CommunityFeed.source = LocalCommunity("http://127.0.0.1:${server.address.port}/")
        val item = CommunityItem(CommunityKind.Effect, "pack", "Pack", "test", "", emptyList(), "", "effects/pack/pack.abmfx", 1,
            System.nanoTime().toString().padStart(64, '0'))
        val refs = effects.indices.associate { effects[it].definition.key to AddedEffectPictureRef(item, "effects/pack/$it.webp", null) }
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        val importer = AddedEffectImport(Desk.context) { engine }
        val screen = Executors.newSingleThreadExecutor()
        val seen = mutableListOf<Int>()
        val watched = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = screen.execute {
                block.run()
                importer.loading?.let { if (seen.lastOrNull() != it.done) seen += it.done }
            }
        }
        fun installed() = effects.count { engine.effects.value.find(it.definition.id) != null }
        fun leftovers() = Desk.context.cacheDir.list().orEmpty().filter { it.startsWith("added-effect-pictures-") }
        suspend fun present() = importer.present(effects.map { Result.success(listOf(it)) }, refs = refs)
        try {
            runBlocking {
                withTimeout(60_000) {
                    present()
                    val first = launch(watched) { importer.install() }
                    while (importer.loading?.done != 1) delay(10)
                    assertEquals("Pack", importer.loading?.title)
                    assertEquals(3, importer.loading?.count)
                    importer.cancelLoading()
                    withTimeout(10_000) { first.join() }
                    assertNull(importer.loading)
                    assertNull(importer.error)
                    assertEquals(false, importer.busy)
                    assertEquals(3, importer.previews.size)
                    assertEquals(0, installed())
                    assertEquals(emptyList<String>(), leftovers())

                    answer.countDown()
                    seen.clear()
                    launch(watched) { importer.install() }.join()
                    assertEquals(listOf(0, 1, 2, 3), seen)
                    assertEquals(emptyList<Any>(), importer.previews)
                    assertEquals(3, installed())
                    assertEquals(emptyList<String>(), leftovers())

                    present()
                    seen.clear()
                    val requests = asked.size
                    launch(watched) { importer.install() }.join()
                    assertEquals(emptyList<Int>(), seen)
                    assertEquals(requests, asked.size)
                    assertEquals(emptyList<Any>(), importer.previews)
                    for (effect in effects) engine.effects.value.find(effect.definition.id)?.let { importer.remove(it) }
                }
            }
        } finally {
            answer.countDown()
            CommunityFeed.source = before
            server.stop(0)
            threads.shutdownNow()
            screen.shutdownNow()
            engine.close()
            work.deleteRecursively()
        }
    }
}
