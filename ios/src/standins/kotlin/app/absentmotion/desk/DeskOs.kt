package app.absentmotion.desk

import java.io.File

object DeskOs {
    val mac = false
    val windows = false
    val linux = false
    val home: File get() = File(platform.Foundation.NSHomeDirectory())
    val dataDir: File get() = app.absentmotion.ios.IosOs.dataDir
    val videosFolder = "Documents/Exports"
    val picturesFolder = "Documents/Exports"
    val musicFolder = "Documents/Exports"
    val documentsFolder = "Documents/Exports"
    val commandKey = "⌘"
    val systemEmoji: File? = null
    val revealLabel: String get() = app.absentmotion.ios.IosOs.revealLabel
    fun systemDark(): Boolean = app.absentmotion.ios.IosOs.systemDark()
    fun openCameraSettings() { open(File(platform.UIKit.UIApplicationOpenSettingsURLString)) }
    fun open(file: File): Boolean {
        val url = if (file.path.contains(":")) platform.Foundation.NSURL.URLWithString(file.path) else platform.Foundation.NSURL.fileURLWithPath(file.path)
        url ?: return false
        platform.UIKit.UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>(), null)
        return true
    }
    fun reveal(file: File) {}
    fun stopTools() {}
}

object DeskNotify {
    fun show(title: String, text: String) {}
}
