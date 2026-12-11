package app.absentmotion.ui.camera

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import app.absentmotion.R
import app.absentmotion.ios.IosHost
import app.absentmotion.ios.IosPick
import app.absentmotion.platform.Uri

@Composable
fun CameraScreen(aspect: Float, onClose: () -> Unit, onCaptured: (Uri, Boolean) -> Unit) {
    val close by rememberUpdatedState(onClose)
    val captured by rememberUpdatedState(onCaptured)
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        IosPick.camera { file, kind ->
            when {
                file != null -> {
                    captured(Uri.fromFile(file), kind == 2)
                    IosHost.native?.saveToPhotos(file.path) {}
                }
                kind == -1 -> { Toast.makeText(context, context.getString(R.string.desk_camera_none), Toast.LENGTH_LONG).show(); close() }
                kind == -2 -> { Toast.makeText(context, context.getString(R.string.camera_permission_blocked), Toast.LENGTH_LONG).show(); close() }
                kind == 3 -> { Toast.makeText(context, context.getString(R.string.camera_error_photo), Toast.LENGTH_LONG).show(); close() }
                else -> close()
            }
        }
    }
}
