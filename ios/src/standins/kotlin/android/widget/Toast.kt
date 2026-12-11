package android.widget

import android.content.Context
import androidx.compose.runtime.mutableStateOf

class Toast private constructor(val text: CharSequence, val duration: Int) {
    fun show() {
        platform.Foundation.NSLog(("AMToast " + text).replace("%", "%%"))
        synchronized(waiting) {
            val shownText = current.value?.text?.toString()
            when {
                shownText == null -> current.value = this
                shownText != text.toString() && waiting.none { it.text.toString() == text.toString() } && waiting.size < 3 -> waiting += this
            }
        }
        shown++
    }
    fun cancel() { synchronized(waiting) { waiting -= this; if (current.value === this) current.value = waiting.removeFirstOrNull() } }
    val serial = shown

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1
        val current = mutableStateOf<Toast?>(null)
        private val waiting = ArrayDeque<Toast>()
        private var shown = 0
        fun done(toast: Toast) { synchronized(waiting) { if (current.value === toast) current.value = waiting.removeFirstOrNull() } }
        @JvmStatic fun makeText(context: Context?, text: CharSequence, duration: Int) = Toast(text, duration)
        @JvmStatic fun makeText(context: Context?, id: Int, duration: Int) = Toast(app.absentmotion.ios.Strings.get(id), duration)
    }
}
