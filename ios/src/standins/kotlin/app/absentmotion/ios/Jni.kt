@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.ios

import app.absentmotion.ios.engine.*
import kotlinx.cinterop.*

internal val jniEnv = am_jni_env().also { platform.posix.setlocale(platform.posix.LC_NUMERIC, "C") }

internal class JniArgs : AutoCloseable {
    private val made = ArrayList<CPointer<AmJni>>()
    private val pins = ArrayList<Pinned<*>>()
    private val refs = ArrayList<StableRef<*>>()
    private val tables = ArrayList<CPointer<*>>()

    private fun wrap(length: Int, data: CPointer<*>?, utf8: Int = 0): CPointer<AmJni> {
        val box = nativeHeap.alloc<AmJni>()
        box.length = length
        box.utf8 = utf8
        box.data = data
        box.owned = 0
        box.step = null
        box.context = null
        return box.ptr.also { made += it }
    }

    private fun <T : Any> pinned(value: T, size: Int, at: (Pinned<T>) -> CPointer<*>): CPointer<AmJni> =
        if (size == 0) wrap(0, null) else wrap(size, at(value.pin().also { pins += it }))

    fun s(value: String?): jstring? = value?.let { v -> pinned(v.toCharArray(), v.length) { it.addressOf(0) } }
    fun b(value: ByteArray?): jbyteArray? = value?.let { v -> pinned(v, v.size) { it.addressOf(0) } }
    fun i(value: IntArray?): jintArray? = value?.let { v -> pinned(v, v.size) { it.addressOf(0) } }
    fun l(value: LongArray?): jlongArray? = value?.let { v -> pinned(v, v.size) { it.addressOf(0) } }
    fun f(value: FloatArray?): jfloatArray? = value?.let { v -> pinned(v, v.size) { it.addressOf(0) } }
    fun d(value: DoubleArray?): jdoubleArray? = value?.let { v -> pinned(v, v.size) { it.addressOf(0) } }
    fun strings(value: Array<String>?): jobjectArray? = value?.let { v ->
        val table = nativeHeap.allocArray<CPointerVar<AmJni>>(v.size.coerceAtLeast(1)).also { tables += it }
        v.forEachIndexed { n, text -> table[n] = s(text) }
        wrap(v.size, table)
    }
    fun step(value: ((Double) -> Boolean)?): jobject? = value?.let { v ->
        val ref = StableRef.create(v).also { refs += it }
        wrap(0, null).also { box ->
            box.pointed.context = ref.asCPointer()
            box.pointed.step = staticCFunction(::stepCall)
        }
    }

    override fun close() {
        made.forEach { nativeHeap.free(it) }
        tables.forEach { nativeHeap.free(it.rawValue) }
        pins.forEach { it.unpin() }
        refs.forEach { it.dispose() }
    }
}

private fun stepCall(context: COpaquePointer?, done: Double): UByte {
    val call = context!!.asStableRef<(Double) -> Boolean>().get()
    return if (runCatching { call(done) }.getOrDefault(false)) 1u else 0u
}

internal inline fun <T> jni(block: JniArgs.() -> T): T = JniArgs().use { it.block() }.also { jniRethrow() }

internal fun jniRethrow() {
    val pending = jniText(am_jni_exception()) ?: return
    val message = pending.substringAfter('\t')
    throw when (pending.substringBefore('\t')) {
        "java/lang/IllegalArgumentException" -> IllegalArgumentException(message)
        "java/lang/IllegalStateException" -> IllegalStateException(message)
        "java/lang/OutOfMemoryError" -> OutOfMemoryError(message)
        else -> RuntimeException(message)
    }
}

internal fun jniText(value: jstring?): String? = value?.let { v ->
    try {
        val p = v.pointed
        if (p.utf8 != 0) p.data?.reinterpret<ByteVar>()?.toKString() ?: ""
        else CharArray(p.length) { p.data!!.reinterpret<UShortVar>()[it].toInt().toChar() }.concatToString()
    } finally { am_jni_free(v) }
}

internal fun jniBytes(value: jbyteArray?): ByteArray? = value?.let { v -> try { v.pointed.data?.readBytes(v.pointed.length) ?: ByteArray(0) } finally { am_jni_free(v) } }
internal fun jniFloats(value: jfloatArray?): FloatArray? = value?.let { v -> try { val d = v.pointed.data?.reinterpret<FloatVar>(); FloatArray(v.pointed.length) { d!![it] } } finally { am_jni_free(v) } }
internal fun jniDoubles(value: jdoubleArray?): DoubleArray? = value?.let { v -> try { val d = v.pointed.data?.reinterpret<DoubleVar>(); DoubleArray(v.pointed.length) { d!![it] } } finally { am_jni_free(v) } }
internal fun jniLongs(value: jlongArray?): LongArray? = value?.let { v -> try { val d = v.pointed.data?.reinterpret<LongVar>(); LongArray(v.pointed.length) { d!![it] } } finally { am_jni_free(v) } }
internal fun jniInts(value: jintArray?): IntArray? = value?.let { v -> try { val d = v.pointed.data?.reinterpret<IntVar>(); IntArray(v.pointed.length) { d!![it] } } finally { am_jni_free(v) } }
internal fun Boolean.jni(): UByte = if (this) 1u else 0u
internal fun UByte.jni(): Boolean = this != 0.toUByte()
