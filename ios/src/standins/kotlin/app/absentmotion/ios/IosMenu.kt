package app.absentmotion.ios

import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import app.absentmotion.ui.home.NativeMenu

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
object IosMenu {
    private val properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, placedAsOverlay = true)

    fun install() {
        NativeMenu.overlay = overlay@{ modifier, label, items ->
            val native = IosHost.native ?: return@overlay
            val s = IosHost.state
            val depth = app.absentmotion.ui.editor.panels.LocalOverlayDepth.current
            val visible = app.absentmotion.ui.editor.panels.NativeOverlay.topDepth <= depth &&
                !app.absentmotion.ui.home.HomeChrome.covered &&
                (s == null || (s.editor == null && s.whatsNew == null && s.projectLinkInput == null && s.exportingFromList == null && s.editingTemplate == null && s.importFailed == null))
            val flat = buildList { items.forEach { item -> add(item to -1); val at = size - 1; item.children.forEach { add(it to at) } } }
            val current by rememberUpdatedState(flat)
            val titles = flat.map { it.first.title }
            val symbols = flat.map { it.first.symbol }
            val parents = flat.map { it.second }
            val picked: (Int) -> Unit = { index -> Main.post { current.getOrNull(index)?.first?.pick?.invoke() } }
            if (visible) {
                UIKitView(
                    factory = { native.menuButton(label, titles, symbols, parents, picked) },
                    modifier = modifier,
                    update = { native.setMenu(it, titles, symbols, parents, picked) },
                    properties = properties,
                )
            }
        }
    }
}
