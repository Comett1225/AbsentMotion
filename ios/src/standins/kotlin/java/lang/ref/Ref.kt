@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package java.lang.ref

class WeakReference<T : Any>(referent: T?) {
    private val ref = referent?.let { kotlin.native.ref.WeakReference(it) }
    fun get(): T? = ref?.get()
    fun clear() = ref?.clear() ?: Unit
}
