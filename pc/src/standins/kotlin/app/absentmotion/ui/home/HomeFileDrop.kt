@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package app.absentmotion.ui.home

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
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draganddrop.positionInRoot
import androidx.compose.ui.geometry.Offset
import app.absentmotion.desk.DeskLibrary
import app.absentmotion.ui.export.DeskFileDrag
import kotlinx.coroutines.launch
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
internal fun DragAndDropEvent.fileTransfer(): Transferable = (nativeEvent as? Transferable) ?: awtTransferable

internal val DragAndDropEvent.dropPosition: Offset get() = positionInRoot

@OptIn(ExperimentalComposeUiApi::class)
internal fun DragAndDropEvent.droppedFiles(): List<File> {
    val transfer = fileTransfer()
    val files = if (transfer.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) runCatching { transfer.getTransferData(DataFlavor.javaFileListFlavor) as? List<*> }.getOrNull().orEmpty() else emptyList()
    return files.filterIsInstance<File>().filter { it.isFile }.ifEmpty {
        val list = transfer.transferDataFlavors.orEmpty().firstOrNull { it.isMimeTypeEqual("text/uri-list") && it.representationClass == String::class.java }
        app.absentmotion.desk.uriListFiles(list?.let { runCatching { transfer.getTransferData(it) as? String }.getOrNull() })
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun homeFileDropTarget(enabled: Boolean, onHover: (Boolean) -> Unit, onFiles: suspend (List<Uri>) -> Unit): Modifier {
    val accept by rememberUpdatedState(enabled)
    val hover by rememberUpdatedState(onHover)
    val receive by rememberUpdatedState(onFiles)
    val scope = rememberCoroutineScope()
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { hover(true) }
            override fun onExited(event: DragAndDropEvent) { hover(false) }
            override fun onEnded(event: DragAndDropEvent) { hover(false) }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                if (!accept) return false
                val files = event.droppedFiles()
                if (files.isEmpty() || DeskFileDrag.own(files)) return false
                DeskLibrary.remember(files)
                val import = receive
                scope.launch { import(files.map(Uri::fromFile)) }
                return true
            }
        }
    }
    return Modifier.dragAndDropTarget(
        shouldStartDragAndDrop = { accept && it.fileTransfer().isDataFlavorSupported(DataFlavor.javaFileListFlavor) },
        target = target,
    )
}
