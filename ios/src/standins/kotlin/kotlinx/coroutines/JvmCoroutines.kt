package kotlinx.coroutines

import java.util.concurrent.ExecutorService
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

suspend fun <T> runInterruptible(context: CoroutineContext = EmptyCoroutineContext, block: () -> T): T = withContext(context) {
    val thread = Thread.currentThread()
    val handle = coroutineContext[Job]?.invokeOnCompletion { cause -> if (cause != null) thread.interrupt() }
    try {
        block()
    } finally {
        handle?.dispose()
        if (coroutineContext[Job]?.isCancelled == true) Thread.interrupted()
    }
}

class ExecutorDispatcher(val executor: ExecutorService) : CloseableCoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute { block.run() }
    override fun close() = executor.shutdown()
}

fun ExecutorService.asCoroutineDispatcher(): ExecutorDispatcher = ExecutorDispatcher(this)
