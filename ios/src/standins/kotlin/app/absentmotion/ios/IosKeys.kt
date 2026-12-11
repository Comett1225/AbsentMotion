package app.absentmotion.ios

import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import app.absentmotion.desk.DeskShortcuts
import app.absentmotion.desk.DeskTyping
import app.absentmotion.editor.EditorState

object IosKeys {
    private fun modal(state: EditorState): Boolean =
        state.exportOpen || state.effectBrowserOpen || state.historyOpen || state.presetsOpen || state.cameraOpen || state.toolOpen != 0 ||
            state.drawing != null || state.fullColor != null || state.keypad != null || state.easingHint || state.ungroupAsk ||
            app.absentmotion.ui.home.DeskModals.open > 0 || app.absentmotion.ui.home.EmbedRequest.templateId != null

    fun handle(state: EditorState, event: KeyEvent, close: () -> Unit): Boolean {
        if (event.type == KeyEventType.KeyDown && DeskShortcuts.viewer?.invoke(event) == true) return true
        if (DeskTyping.active == 0 && app.absentmotion.ui.editor.DrawingKeys.handle(state, event)) return true
        if (event.type != KeyEventType.KeyDown || DeskTyping.active > 0 || modal(state)) return false
        val action = DeskShortcuts.find(DeskShortcuts.chord(event)) { !it.global } ?: return false
        return DeskShortcuts.run(state, action, close)
    }
}

object IosSideButtons {
    fun watch() {
        platform.Foundation.NSNotificationCenter.defaultCenter.addObserverForName(platform.GameController.GCMouseDidConnectNotification, null, platform.Foundation.NSOperationQueue.mainQueue) { note ->
            (note?.`object` as? platform.GameController.GCMouse)?.let(::hook)
        }
        platform.GameController.GCMouse.mice().filterIsInstance<platform.GameController.GCMouse>().forEach(::hook)
    }

    private fun hook(mouse: platform.GameController.GCMouse) {
        mouse.mouseInput?.auxiliaryButtons?.filterIsInstance<platform.GameController.GCControllerButtonInput>()?.take(2)?.forEachIndexed { index, button ->
            button.pressedChangedHandler = { _, _, pressed -> if (pressed) Main.post { app.absentmotion.ui.editor.DeskTimelineControls.slide?.invoke(index == 1) } }
        }
    }
}
