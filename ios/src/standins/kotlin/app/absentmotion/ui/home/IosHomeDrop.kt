package app.absentmotion.ui.home

import androidx.compose.ui.Modifier
import app.absentmotion.platform.Uri

internal fun homeFileDropTarget(enabled: Boolean, onHover: (Boolean) -> Unit, onFiles: suspend (List<Uri>) -> Unit): Modifier = Modifier
