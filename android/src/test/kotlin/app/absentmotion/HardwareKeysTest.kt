package app.absentmotion

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import app.absentmotion.desk.DeskShortcuts
import app.absentmotion.desk.MenuKey
import app.absentmotion.desk.Shortcut
import app.absentmotion.ui.editor.lockedAxis
import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareKeysTest {
    @Test fun newDefaultsFindTheirActions() {
        assertEquals(Shortcut.Save, DeskShortcuts.find(MenuKey(Key.S)))
        assertEquals(Shortcut.SizeTool, DeskShortcuts.find(MenuKey(Key.S, command = false)))
        assertEquals(Shortcut.GroupLayers, DeskShortcuts.find(MenuKey(Key.G)))
        assertEquals(Shortcut.UngroupLayer, DeskShortcuts.find(MenuKey(Key.G, shift = true)))
        assertEquals(Shortcut.SkewTool, DeskShortcuts.find(MenuKey(Key.G, command = false)))
        assertEquals(Shortcut.MoveLeft, DeskShortcuts.find(MenuKey(Key.DirectionLeft)))
        assertEquals(Shortcut.MoveDown10, DeskShortcuts.find(MenuKey(Key.DirectionDown, shift = true)))
        assertEquals(Shortcut.PreviousFrame, DeskShortcuts.find(MenuKey(Key.DirectionLeft, command = false)))
        assertEquals(Shortcut.Back10, DeskShortcuts.find(MenuKey(Key.DirectionLeft, command = false, shift = true)))
    }

    @Test fun noTwoDefaultsShareAKey() {
        val all = Shortcut.entries.flatMap { it.defaults }
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun shiftDragKeepsTheLongerAxis() {
        assertEquals(Offset(30f, 0f), lockedAxis(Offset(30f, -12f)))
        assertEquals(Offset(0f, -40f), lockedAxis(Offset(5f, -40f)))
        assertEquals(Offset(-8f, 0f), lockedAxis(Offset(-8f, 8f)))
    }
}
