@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R

import app.absentmotion.ui.theme.Am
import androidx.compose.ui.res.stringResource
import java.io.File
import platform.Foundation.NSURL
import platform.WebKit.WKWebView

@Composable
fun HelpScreen(page: String = "index.html", onClose: () -> Unit) {
    val clean = page.substringBefore('#').takeIf { !it.startsWith("/") && !it.contains("..") } ?: "index.html"
    val root = File(android.content.AssetManager.root(), "help")
    val language = app.absentmotion.ios.Strings.loaded.tag.substringBefore('-')
    val file = File(root, "$language/$clean").takeIf { language != "en" && it.isFile } ?: File(root, clean)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        app.absentmotion.ui.editor.panels.NativeOverlayLayer {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterEnd) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.done), color = Am.Navy) }
            }
            UIKitView(
                factory = {
                    WKWebView().apply {
                        val url = NSURL.fileURLWithPath(file.path) + page.substringAfter('#', "").takeIf { it.isNotEmpty() }
                        loadFileURL(url, allowingReadAccessToURL = NSURL.fileURLWithPath(root.path))
                    }
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
        }
    }
}

private operator fun NSURL.plus(anchor: String?): NSURL = anchor?.let { NSURL.URLWithString("#$it", relativeToURL = this) } ?: this
