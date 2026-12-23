package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.Exporter
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LargeSceneExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun exportsAFrameFromThousandsOfImportedVectorLayers() = runBlocking {
        val vector = listOf(
            XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to "16,9,0")))),
            XmlNode("fillColor", mapOf("value" to "#ffff0000")),
            XmlNode("path", mapOf("d" to "M-16 -9 L16 -9 L16 9 L-16 9 Z")),
        )
        val layers = List(2400) { index ->
            val start = if (index == 0) 0 else 1000
            XmlNode("shape", mapOf("id" to "${index + 1}", "fillType" to "color",
                "startTime" to "$start", "endTime" to "${start + 999}"), vector)
        }
        val empty = Scene.create("Vectors", 32, 18, 30, 0)
        val scene = Scene(empty.node.with("totalTime", "1999").copy(children = layers))
        val root = temp.newFolder("exports")
        val old = System.setProperty("am.exports", root.absolutePath)
        val engine = EngineThread(0)
        try {
            val exporter = Exporter(Desk.context, engine, MediaStoreExport(Desk.context))
            val result = exporter.export(ExportKind.Frame, scene, ExportSettings(18, 30), 0, "vectors") {}
            val image = ImageIO.read(checkNotNull(result.uris.single().toFile()))
            assertEquals(32, image.width)
            assertEquals(18, image.height)
            assertEquals(0xffff0000.toInt(), image.getRGB(16, 9))
        } finally {
            engine.close()
            if (old == null) System.clearProperty("am.exports") else System.setProperty("am.exports", old)
        }
    }
}
