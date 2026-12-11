package java.util.concurrent.atomic

open class AtomicBoolean(initial: Boolean = false) {
    private var v = initial
    fun get(): Boolean = synchronized(this) { v }
    fun set(value: Boolean) = synchronized(this) { v = value }
    fun lazySet(value: Boolean) = set(value)
    fun getAndSet(value: Boolean): Boolean = synchronized(this) { v.also { v = value } }
    fun compareAndSet(expect: Boolean, update: Boolean): Boolean = synchronized(this) { if (v == expect) { v = update; true } else false }
    override fun toString() = get().toString()
}

open class AtomicInteger(initial: Int = 0) : Number() {
    private var v = initial
    fun get(): Int = synchronized(this) { v }
    fun set(value: Int) = synchronized(this) { v = value }
    fun lazySet(value: Int) = set(value)
    fun getAndSet(value: Int): Int = synchronized(this) { v.also { v = value } }
    fun compareAndSet(expect: Int, update: Int): Boolean = synchronized(this) { if (v == expect) { v = update; true } else false }
    fun incrementAndGet(): Int = synchronized(this) { ++v }
    fun decrementAndGet(): Int = synchronized(this) { --v }
    fun getAndIncrement(): Int = synchronized(this) { v++ }
    fun getAndDecrement(): Int = synchronized(this) { v-- }
    fun addAndGet(delta: Int): Int = synchronized(this) { v += delta; v }
    fun getAndAdd(delta: Int): Int = synchronized(this) { v.also { v += delta } }
    fun updateAndGet(f: (Int) -> Int): Int = synchronized(this) { v = f(v); v }
    fun getAndUpdate(f: (Int) -> Int): Int = synchronized(this) { v.also { v = f(v) } }
    fun accumulateAndGet(x: Int, f: (Int, Int) -> Int): Int = synchronized(this) { v = f(v, x); v }
    override fun toByte(): Byte = get().toByte()
    override fun toShort(): Short = get().toShort()
    override fun toInt(): Int = get()
    override fun toLong(): Long = get().toLong()
    override fun toFloat(): Float = get().toFloat()
    override fun toDouble(): Double = get().toDouble()
    override fun toString() = get().toString()
}

open class AtomicLong(initial: Long = 0) : Number() {
    private var v = initial
    fun get(): Long = synchronized(this) { v }
    fun set(value: Long) = synchronized(this) { v = value }
    fun lazySet(value: Long) = set(value)
    fun getAndSet(value: Long): Long = synchronized(this) { v.also { v = value } }
    fun compareAndSet(expect: Long, update: Long): Boolean = synchronized(this) { if (v == expect) { v = update; true } else false }
    fun incrementAndGet(): Long = synchronized(this) { ++v }
    fun decrementAndGet(): Long = synchronized(this) { --v }
    fun getAndIncrement(): Long = synchronized(this) { v++ }
    fun getAndDecrement(): Long = synchronized(this) { v-- }
    fun addAndGet(delta: Long): Long = synchronized(this) { v += delta; v }
    fun getAndAdd(delta: Long): Long = synchronized(this) { v.also { v += delta } }
    fun updateAndGet(f: (Long) -> Long): Long = synchronized(this) { v = f(v); v }
    fun getAndUpdate(f: (Long) -> Long): Long = synchronized(this) { v.also { v = f(v) } }
    fun accumulateAndGet(x: Long, f: (Long, Long) -> Long): Long = synchronized(this) { v = f(v, x); v }
    override fun toByte(): Byte = get().toByte()
    override fun toShort(): Short = get().toShort()
    override fun toInt(): Int = get().toInt()
    override fun toLong(): Long = get()
    override fun toFloat(): Float = get().toFloat()
    override fun toDouble(): Double = get().toDouble()
    override fun toString() = get().toString()
}

open class AtomicReference<V>(initial: V) {
    private var v = initial
    fun get(): V = synchronized(this) { v }
    fun set(value: V) = synchronized(this) { v = value }
    fun lazySet(value: V) = set(value)
    fun getAndSet(value: V): V = synchronized(this) { v.also { v = value } }
    fun compareAndSet(expect: V, update: V): Boolean = synchronized(this) { if (v === expect) { v = update; true } else false }
    fun updateAndGet(f: (V) -> V): V = synchronized(this) { v = f(v); v }
    fun getAndUpdate(f: (V) -> V): V = synchronized(this) { v.also { v = f(v) } }
    override fun toString() = get().toString()
}

@Suppress("FunctionName")
fun <V> AtomicReference(): AtomicReference<V?> = AtomicReference(null)
