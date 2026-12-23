package kotlin.concurrent

import java.util.concurrent.locks.Lock

fun thread(
    start: Boolean = true,
    isDaemon: Boolean = false,
    contextClassLoader: Any? = null,
    name: String? = null,
    priority: Int = -1,
    block: () -> Unit,
): Thread {
    val thread = if (name != null) Thread(Runnable(block), name) else Thread(Runnable(block))
    thread.isDaemon = isDaemon
    if (priority > 0) thread.priority = priority
    if (start) thread.start()
    return thread
}

inline fun <T> Lock.withLock(action: () -> T): T {
    lock()
    try {
        return action()
    } finally {
        unlock()
    }
}
