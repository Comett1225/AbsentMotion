package app.absentmotion.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskEncoderPickTest {
    private val names = listOf("h264_nvenc", "h264_mf", "h264_ffamp")
    private fun hardware(name: String) = !name.endsWith("_ffamp")

    @Test fun aHardwareEncoderThatIsBusyForAMomentIsTriedAgainBeforeTheSoftwareOne() = runBlocking {
        var waited = 0
        val tries = mutableListOf<Pair<String, Boolean>>()
        val picked = pickEncoder(names, ::hardware, { name, fresh -> tries += name to fresh; name == "h264_ffamp" || name == "h264_mf" && fresh }) { waited++ }
        assertEquals("h264_mf", picked)
        assertEquals(1, waited)
        assertEquals(listOf("h264_nvenc" to false, "h264_mf" to false, "h264_ffamp" to false, "h264_nvenc" to true, "h264_mf" to true), tries)
    }

    @Test fun softwareIsUsedOnlyWhenTheHardwareEncodersStillRefuse() = runBlocking {
        var waited = 0
        assertEquals("h264_ffamp", pickEncoder(names, ::hardware, { name, _ -> name == "h264_ffamp" }) { waited++ })
        assertEquals(1, waited)
        assertEquals("h264_nvenc", pickEncoder(names, ::hardware, { _, _ -> true }) { waited++ })
        assertEquals(1, waited)
        assertEquals("libsvtav1", pickEncoder(listOf("libsvtav1"), ::hardware, { _, _ -> true }) { waited++ })
        assertNull(pickEncoder(names, ::hardware, { _, _ -> false }) { waited++ })
        assertEquals(1, waited)
    }

    @Test fun theExportPageNeverCallsANvidiaOrMediaFoundationComputerSlowForH264() {
        for (listed in listOf(listOf("h264_nvenc", "h264_mf", "h264_ffamp"), listOf("h264_mf", "h264_ffamp"), listOf("h264_nvenc", "h264_ffamp"))) {
            val caps = DeskEncoders.videoCaps { codec -> if (codec == Codec.H264) listed else emptyList() } + EncoderCaps("aac", AudioCodec.Aac.mime, false, maxChannels = 2)
            val report = DeviceReport("k", caps)
            for (side in listOf(240, 360, 480, 540, 720, 1080, 1440, 2160)) for (fps in listOf(24, 30, 60, 120)) for ((w, h) in listOf(side * 16 / 9 to side, side to side * 16 / 9, side to side)) {
                val width = (w + 1) and 1.inv()
                val height = (h + 1) and 1.inv()
                assertEquals("$listed ${width}x$height $fps", Support.Supported, report.check(ExportSettings(side, fps), width, height))
            }
        }
    }
}
