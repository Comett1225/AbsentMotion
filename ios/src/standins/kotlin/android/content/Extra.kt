package android.content

import android.net.Uri

open class ContentValues {
    private val values = LinkedHashMap<String, Any?>()
    fun put(key: String, value: String?) { values[key] = value }
    fun put(key: String, value: Int?) { values[key] = value }
    fun put(key: String, value: Long?) { values[key] = value }
    fun put(key: String, value: Boolean?) { values[key] = value }
    fun putNull(key: String) { values[key] = null }
    fun get(key: String): Any? = values[key]
    fun containsKey(key: String): Boolean = values.containsKey(key)
    fun clear() = values.clear()
}

open class ClipboardManager {
    var primaryClip: ClipData?
        get() = platform.UIKit.UIPasteboard.generalPasteboard.string?.let { ClipData.newPlainText(null, it) }
        set(value) { platform.UIKit.UIPasteboard.generalPasteboard.string = value?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(null)?.toString() }
    fun setPrimaryClip(clip: ClipData) { primaryClip = clip }
    fun hasPrimaryClip(): Boolean = platform.UIKit.UIPasteboard.generalPasteboard.hasStrings
    fun clearPrimaryClip() { primaryClip = null }
    fun addPrimaryClipChangedListener(listener: OnPrimaryClipChangedListener) = Unit
    fun removePrimaryClipChangedListener(listener: OnPrimaryClipChangedListener) = Unit
    fun interface OnPrimaryClipChangedListener { fun onPrimaryClipChanged() }
}
