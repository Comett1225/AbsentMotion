package java.util.concurrent.atomic

open class AtomicBoolean(initial: Boolean = false) {
    private val v = kotlin.concurrent.AtomicInt(if (initial) 1 else 0)
    fun get(): Boolean = v.value != 0
    fun set(value: Boolean) { v.value = if (value) 1 else 0 }
    fun lazySet(value: Boolean) = set(value)
    fun getAndSet(value: Boolean): Boolean = v.getAndSet(if (value) 1 else 0) != 0
    fun compareAndSet(expect: Boolean, update: Boolean): Boolean = v.compareAndSet(if (expect) 1 else 0, if (update) 1 else 0)
    override fun toString() = get().toString()
}

open class AtomicInteger(initial: Int = 0) : Number() {
    private val v = kotlin.concurrent.AtomicInt(initial)
    fun get(): Int = v.value
    fun set(value: Int) { v.value = value }
    fun lazySet(value: Int) = set(value)
    fun getAndSet(value: Int): Int = v.getAndSet(value)
    fun compareAndSet(expect: Int, update: Int): Boolean = v.compareAndSet(expect, update)
    fun incrementAndGet(): Int = v.incrementAndGet()
    fun decrementAndGet(): Int = v.decrementAndGet()
    fun getAndIncrement(): Int = v.getAndIncrement()
    fun getAndDecrement(): Int = v.getAndDecrement()
    fun addAndGet(delta: Int): Int = v.addAndGet(delta)
    fun getAndAdd(delta: Int): Int = v.getAndAdd(delta)
    fun updateAndGet(f: (Int) -> Int): Int {
        while (true) {
            val old = v.value
            val new = f(old)
            if (v.compareAndSet(old, new)) return new
        }
    }
    fun getAndUpdate(f: (Int) -> Int): Int {
        while (true) {
            val old = v.value
            if (v.compareAndSet(old, f(old))) return old
        }
    }
    fun accumulateAndGet(x: Int, f: (Int, Int) -> Int): Int = updateAndGet { f(it, x) }
    override fun toByte(): Byte = get().toByte()
    override fun toShort(): Short = get().toShort()
    override fun toInt(): Int = get()
    override fun toLong(): Long = get().toLong()
    override fun toFloat(): Float = get().toFloat()
    override fun toDouble(): Double = get().toDouble()
    override fun toString() = get().toString()
}

open class AtomicLong(initial: Long = 0) : Number() {
    private val v = kotlin.concurrent.AtomicLong(initial)
    fun get(): Long = v.value
    fun set(value: Long) { v.value = value }
    fun lazySet(value: Long) = set(value)
    fun getAndSet(value: Long): Long = v.getAndSet(value)
    fun compareAndSet(expect: Long, update: Long): Boolean = v.compareAndSet(expect, update)
    fun incrementAndGet(): Long = v.incrementAndGet()
    fun decrementAndGet(): Long = v.decrementAndGet()
    fun getAndIncrement(): Long = v.getAndIncrement()
    fun getAndDecrement(): Long = v.getAndDecrement()
    fun addAndGet(delta: Long): Long = v.addAndGet(delta)
    fun getAndAdd(delta: Long): Long = v.getAndAdd(delta)
    fun updateAndGet(f: (Long) -> Long): Long {
        while (true) {
            val old = v.value
            val new = f(old)
            if (v.compareAndSet(old, new)) return new
        }
    }
    fun getAndUpdate(f: (Long) -> Long): Long {
        while (true) {
            val old = v.value
            if (v.compareAndSet(old, f(old))) return old
        }
    }
    fun accumulateAndGet(x: Long, f: (Long, Long) -> Long): Long = updateAndGet { f(it, x) }
    override fun toByte(): Byte = get().toByte()
    override fun toShort(): Short = get().toShort()
    override fun toInt(): Int = get().toInt()
    override fun toLong(): Long = get()
    override fun toFloat(): Float = get().toFloat()
    override fun toDouble(): Double = get().toDouble()
    override fun toString() = get().toString()
}

open class AtomicReference<V>(initial: V) {
    private val v = kotlin.concurrent.AtomicReference(initial)
    fun get(): V = v.value
    fun set(value: V) { v.value = value }
    fun lazySet(value: V) = set(value)
    fun getAndSet(value: V): V = v.getAndSet(value)
    fun compareAndSet(expect: V, update: V): Boolean = v.compareAndSet(expect, update)
    fun updateAndGet(f: (V) -> V): V {
        while (true) {
            val old = v.value
            val new = f(old)
            if (v.compareAndSet(old, new)) return new
        }
    }
    fun getAndUpdate(f: (V) -> V): V {
        while (true) {
            val old = v.value
            if (v.compareAndSet(old, f(old))) return old
        }
    }
    override fun toString() = get().toString()
}

@Suppress("FunctionName")
fun <V> AtomicReference(): AtomicReference<V?> = AtomicReference(null)
