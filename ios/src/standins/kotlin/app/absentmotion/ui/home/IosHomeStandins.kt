package app.absentmotion.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.absentmotion.R
import app.absentmotion.library.ProjectQrMaxPictures
import app.absentmotion.platform.Context
import app.absentmotion.platform.Uri

internal class QrPicturePickers(val gallery: () -> Unit, val files: () -> Unit)

@Composable
internal fun rememberQrPicturePickers(onPictures: (List<Uri>) -> Unit): QrPicturePickers = QrPicturePickers(
    gallery = { app.absentmotion.ios.IosPick.media(2, ProjectQrMaxPictures) { if (it.isNotEmpty()) onPictures(it.take(ProjectQrMaxPictures)) } },
    files = { app.absentmotion.ios.IosPick.files(listOf("public.image"), true) { if (it.isNotEmpty()) onPictures(it.take(ProjectQrMaxPictures)) } },
)

internal fun projectQrDropTarget(enabled: Boolean, onPictures: (List<Uri>) -> Unit): Modifier = Modifier

internal fun readProjectQrPicture(context: Context, uri: Uri): List<String> = uri.path?.let { app.absentmotion.ios.IosHost.native?.qrCodes(it) }.orEmpty()

internal fun sendDeviceName(context: Context): String = platform.UIKit.UIDevice.currentDevice.name.take(64).ifBlank { "iPhone" }

internal fun sendWifiName(context: Context): String? = null

internal fun wifiSettings(context: Context): (() -> Unit)? = null

internal fun holdFastWifi(context: Context): () -> Unit = {}

internal fun sendHelp(): Pair<Int, Int?> = R.string.send_help_linux to null

internal fun openSendSettings() {}

@Composable
internal fun SendPermitted(onClose: () -> Unit, content: @Composable () -> Unit) = content()

@Composable
internal fun SendScanner(modifier: Modifier, onClose: () -> Unit, onText: (String) -> Unit) = Box(modifier)

internal object Updater {
    fun inApp(context: Context, source: UpdateSource): Boolean = false
    fun reveal(): Boolean = false
}
