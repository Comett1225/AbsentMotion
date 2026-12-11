package kotlinx.coroutines

import java.util.concurrent.ExecutorService
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

suspend fun <T> runInterruptible(context: CoroutineContext = EmptyCoroutineContext, block: () -> T): T = withContext(context) { block() }

class ExecutorDispatcher(val executor: ExecutorService) : CloseableCoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute { block.run() }
    override fun close() = executor.shutdown()
}

fun ExecutorService.asCoroutineDispatcher(): ExecutorDispatcher = ExecutorDispatcher(this)
