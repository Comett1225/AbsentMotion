package app.absentmotion.ui.camera

data class CameraDevice(val id: String, val name: String)

class CameraDevices(val video: List<CameraDevice>, val audio: List<CameraDevice>)

class CameraInput(val video: CameraDevice, val audio: CameraDevice?) {
    val fake: Boolean get() = video.id == FAKE

    companion object {
        const val FAKE = "fake"
    }
}

object DeskCameraSource {
    val fakeRequested: Boolean get() = System.getProperty("am.fakeCamera") == "true" || System.getenv("AM_FAKE_CAMERA") == "1"
    val fakeDevices = CameraDevices(listOf(CameraDevice(CameraInput.FAKE, "Test pattern")), listOf(CameraDevice(CameraInput.FAKE, "Test tone")))
}

interface CameraFeed {
    val stopping: Boolean
    fun finish(timeoutMs: Long = 8000): Boolean
    fun photo(): ByteArray?
    fun stop()
}
