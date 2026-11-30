package app.absentmotion.ui.home

import android.app.Activity
import android.content.ContextWrapper
import android.net.Uri
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun homeFileDropTarget(enabled: Boolean, onHover: (Boolean) -> Unit, onFiles: suspend (List<Uri>) -> Unit): Modifier {
    val accept by rememberUpdatedState(enabled)
    val hover by rememberUpdatedState(onHover)
    val receive by rememberUpdatedState(onFiles)
    val scope = rememberCoroutineScope()
    val viewContext = LocalView.current.context
    val activity = remember(viewContext) {
        generateSequence(viewContext) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    }
    val target = remember(activity) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { hover(true) }
            override fun onExited(event: DragAndDropEvent) { hover(false) }
            override fun onEnded(event: DragAndDropEvent) { hover(false) }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                if (!accept) return false
                val drag = event.toAndroidDragEvent()
                val clip = drag.clipData ?: return false
                val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                    .filter { it.scheme == "content" || it.scheme == "file" }
                if (uris.isEmpty()) return false
                val permissions = activity?.requestDragAndDropPermissions(drag)
                val import = receive
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try { import(uris) } finally { permissions?.release() }
                }
                return true
            }
        }
    }
    return Modifier.dragAndDropTarget(
        shouldStartDragAndDrop = { accept && it.toAndroidDragEvent().clipDescription != null },
        target = target,
    )
}
