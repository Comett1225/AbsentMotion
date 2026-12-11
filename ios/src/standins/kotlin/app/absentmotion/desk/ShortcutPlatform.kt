package app.absentmotion.desk

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key

object ShortcutPlatform {
    val prefs: android.content.SharedPreferences? get() = android.content.SharedPreferences.named("desk")
    val mac: Boolean get() = true
    val commandKey: String get() = "⌘"
    fun isCommand(event: KeyEvent): Boolean = event.isMetaPressed
    fun bindable(event: KeyEvent): Boolean = event.key != Key.Unknown
    fun keyName(key: Key): String = key.toString().removePrefix("Key: ")
}
