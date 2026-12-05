package app.absentmotion.media

import android.content.Context
import android.net.Uri
import app.absentmotion.desk.DeskMedia
import app.absentmotion.export.BundleFolder
import app.absentmotion.export.Codec
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MatroskaWriter
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.Smoothing
import app.absentmotion.export.frameDurationNs
import app.absentmotion.export.frameTimeMs
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.exportFrameMs
import app.absentmotion.model.pairAround
import app.absentmotion.model.videoTimeUs
import app.absentmotion.ui.export.playSize
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.io.RandomAccessFile
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode

class DeskExportFixesTest {
    private val dir = File("build/export-fixes").absoluteFile.also { it.deleteRecursively(); it.mkdirs() }

    private fun vint(data: ByteArray, at: Int, marker: Boolean): Pair<Long, Int> {
        val first = data[at].toInt() and 0xFF
        var length = 1
        while (length <= 8 && first and (0x80 ushr (length - 1)) == 0) length++
        var value = (if (marker) first else first and (0xFF ushr length)).toLong()
        for (i in 1 until length) value = (value shl 8) or (data[at + i].toLong() and 0xFF)
        return value to length
    }

    private fun children(data: ByteArray, from: Int, to: Long): List<Triple<Long, Int, Long>> = buildList {
        var at = from
        while (at < to) {
            val (id, idLength) = vint(data, at, true)
            val (size, sizeLength) = vint(data, at + idLength, false)
            add(Triple(id, at + idLength + sizeLength, size))
            at = (at + idLength + sizeLength + size).toInt()
        }
    }

    private fun uint(data: ByteArray, at: Int, size: Long) = (0 until size.toInt()).fold(0L) { v, i -> (v shl 8) or (data[at + i].toLong() and 0xFF) }

    @Test fun matroskaFromAComputerCuesTheFirstVideoKeyframeWhenSoundComesFirst() {
        val file = File(dir, "cues.mkv")
        RandomAccessFile(file, "rw").use { raf ->
            val writer = MatroskaWriter(raf.channel)
            writer.start(listOf(
                MatroskaWriter.Track(true, "V_MPEG4/ISO/AVC", byteArrayOf(1, 2, 3), 320, 240, frameDurationNs(30)),
                MatroskaWriter.Track(false, "A_AAC", byteArrayOf(0x12, 0x10), sampleRate = 48000.0, channels = 2),
            ))
            for (k in 0 until 30) {
                writer.write(1, ByteArray(20), k * 1_000_000L / 30, true)
                writer.write(0, ByteArray(100), k * 1_000_000L / 30, k == 0)
            }
            writer.finish()
        }
        val data = file.readBytes()
        val (_, headerAt, headerSize) = children(data, 0, data.size.toLong()).first()
        val (_, segmentAt, segmentSize) = children(data, (headerAt + headerSize).toInt(), data.size.toLong()).first()
        val cues = children(data, segmentAt, segmentAt + segmentSize).single { it.first == 0x1C53BB6BL }
        val points = children(data, cues.second, cues.second + cues.third).map { cue ->
            val (time, position) = children(data, cue.second, cue.second + cue.third)
            val track = children(data, position.second, position.second + position.third).first()
            uint(data, time.second, time.third) to uint(data, track.second, track.third)
        }
        assertEquals(listOf(0L to 1L), points)
    }

    @Test fun everyLibraryEncoderIsSoftwareAndPlatformEncodersAreNot() {
        for (name in listOf("h264_ffamp", "libsvtav1", "libaom-av1", "libvpx-vp9", "liboapv")) assertTrue(name, FfampEngine.software(name))
        for (name in listOf("h264_videotoolbox", "hevc_videotoolbox", "h264_mf", "hevc_mf", "h264_vaapi", "hevc_vaapi", "h264_nvenc", "av1_qsv", "vp9_qsv")) assertFalse(name, FfampEngine.software(name))
        val listed = FfampEngine.encoders()
        for ((name, codec) in listOf("libsvtav1" to Codec.Av1, "libvpx-vp9" to Codec.Vp9, "liboapv" to Codec.Apv, "h264_ffamp" to Codec.H264)) {
            if (name in listed) assertTrue(name, FfampEngine.encoderWorks(name, ExportSettings(144, 30, codec), 256, 144))
        }
        if ("libaom-av1" !in listed) assertFalse(FfampEngine.encoderWorks("libaom-av1", ExportSettings(144, 30, Codec.Av1), 256, 144))
    }

    @Test fun smoothingWithMotionBlurStartsFromTheFrameThePreviewShows() {
        val scene = Scene.create("t", 1920, 1080, 30, 0)
        val clip = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "9999", "fillType" to "media",
            "fillVideo" to "file:/clip.mp4", "inTime" to "0", "outTime" to "10000", "s" to ".rect")))
        for (clipFps in listOf(50, 60)) {
            val stamps = LongArray(clipFps * 10) { it * 1_000_000L / clipFps }
            for (method in listOf(FrameInterpolation.Blend, FrameInterpolation.Flow)) for (k in 1 until 20) {
                val timeMs = frameTimeMs(scene, 30, k)
                val shown = stamps.ptsAt(clip.videoTimeUs(timeMs, scene))
                val frame = clip.smoothFrame(exportFrameMs(timeMs, 30), scene, stamps, 30, 1.0, Smoothing(method, blur = MotionBlur.Medium)) { shown }!!
                assertEquals("$clipFps fps, $method, frame $k", shown, frame.pair.a)
                assertEquals(stamps[stamps.indexOfFirst { it == shown } + 1], frame.pair.b)
                assertEquals(0f, frame.pair.t)
                assertTrue(frame.blur > 0f)
            }
        }
        val fifty = LongArray(500) { it * 1_000_000L / 50 }
        val timeMs = frameTimeMs(scene, 30, 1)
        assertNotEquals(clip.pairAround(exportFrameMs(timeMs, 30), scene, fifty)!!.pair.a, fifty.ptsAt(clip.videoTimeUs(timeMs, scene)))
    }

    @Test fun aTurnedVideoIsPlayedUprightInTheExportPreview() {
        assertEquals(720 to 404, playSize(mapOf("width" to "1920", "height" to "1080"), 720))
        assertEquals(404 to 720, playSize(mapOf("width" to "1920", "height" to "1080", "rotation" to "90"), 720))
        assertEquals(404 to 720, playSize(mapOf("width" to "1920", "height" to "1080", "rotation" to "-90"), 720))
        assertEquals(720 to 404, playSize(mapOf("width" to "1920", "height" to "1080", "rotation" to "180"), 720))
        assertEquals(null, playSize(mapOf("width" to "1920"), 720))
    }

    @Test fun bundleFolderPutsSequencesInTheirFolderAndWritesThroughAPartFile() {
        val store = BundleFolder(dir)
        val folder = store.sequenceFolder("frames", "image/png")
        val saved = store.save(folder, "frame_00001.png", "image/png") { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(File(File(dir, folder), "frame_00001.png").path, saved.toFile()?.path)
        assertTrue(File(dir, "frames").isDirectory)
        assertEquals(listOf("frame_00001.png"), File(dir, folder).list()!!.toList())
        assertEquals("frames (2)", store.sequenceFolder("frames", "image/png"))
        val open = store.open(null, "movie.mp4", "video/mp4")
        java.io.FileOutputStream(open.fd).write(byteArrayOf(4, 5))
        assertFalse(File(dir, "movie.mp4").exists())
        assertEquals(1, dir.list()!!.count { it.endsWith(".part") })
        val published = open.publish()
        assertEquals(File(dir, "movie.mp4").path, published.toFile()?.path)
        assertEquals(2L, File(dir, "movie.mp4").length())
        assertTrue(dir.list()!!.none { it.endsWith(".part") })
        val someoneElses = File(dir, "demo.absproj.part").apply { writeBytes(byteArrayOf(9, 9, 9)) }
        store.open(null, "demo.absproj", "application/octet-stream").discard()
        assertEquals(3L, someoneElses.length())
        someoneElses.delete()
        assertTrue(runCatching { store.save(null, "broken.mp4", "video/mp4") { error("stopped") } }.isFailure)
        assertTrue(dir.list()!!.none { it.startsWith("broken") || it.endsWith(".part") })
        val discarded = store.open(null, "gone.mp4", "video/mp4")
        discarded.discard()
        assertTrue(dir.list()!!.none { it.startsWith("gone") || it.endsWith(".part") })
    }

    @Test fun twoBundleExportsWithOneNameKeepBothFilesWithNormalPermissions() {
        val store = BundleFolder(dir)
        val first = store.open(null, "clip.mp4", "video/mp4")
        val second = store.open(null, "clip.mp4", "video/mp4")
        java.io.FileOutputStream(first.fd).write(byteArrayOf(1))
        java.io.FileOutputStream(second.fd).write(byteArrayOf(2, 2))
        val a = first.publish().toFile()!!
        val b = second.publish().toFile()!!
        assertEquals(listOf(1L, 2L), listOf(a.length(), b.length()))
        assertEquals(setOf("clip.mp4", "clip (2).mp4"), setOf(a.name, b.name))
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            val plain = File(dir, "plain.bin").apply { createNewFile() }
            assertEquals(java.nio.file.Files.getPosixFilePermissions(plain.toPath()), java.nio.file.Files.getPosixFilePermissions(a.toPath()))
        }
    }

    @Test fun anImportedGifRecordsTheSizeAndRateItWasEncodedAt() {
        val plan = GifPlan(File("a.gif"), File("a.mp4"), null, 102, 76, 10)
        assertEquals(plan.copy(width = 100, height = 74, fps = 12), FfampEngine.madeGif(plan, doubleArrayOf(100.0, 74.0, 12.0, 1000.0, 0.0, 3.0)))
        assertEquals(plan, FfampEngine.madeGif(plan, doubleArrayOf(0.0, 0.0, 0.0)))
        val gif = File(dir, "odd.gif")
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(gif).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            repeat(4) { frame ->
                val image = BufferedImage(65, 47, BufferedImage.TYPE_INT_RGB)
                for (y in 0 until 47) for (x in 0 until 65) image.setRGB(x, y, if ((x + frame * 7) % 20 < 10) 0xff2266 else 0x33cc00)
                val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null)
                val root = metadata.getAsTree(metadata.nativeMetadataFormatName) as IIOMetadataNode
                (root.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode).setAttribute("delayTime", "8")
                metadata.setFromTree(metadata.nativeMetadataFormatName, root)
                writer.writeToSequence(IIOImage(image, null, metadata), null)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        val result = runBlocking { gifVideo(Context(), Uri.fromFile(gif)) }!!
        try {
            val facts = DeskMedia.probe(result.files[0])
            assertEquals(facts["width"], result.media.node["width"])
            assertEquals(facts["height"], result.media.node["height"])
            assertEquals(facts["width"]?.toInt(), result.width)
            assertEquals(facts["height"]?.toInt(), result.height)
        } finally {
            result.files.forEach { it.delete() }
        }
    }
}
