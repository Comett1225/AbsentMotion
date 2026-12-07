package app.absentmotion.library

import kotlinx.coroutines.asCoroutineDispatcher
import app.absentmotion.model.Scene
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object DiskThread {
    val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "am-disk").apply { isDaemon = true } }
    val dispatcher = executor.asCoroutineDispatcher()
}

class SaveQueue<T : Any>(
    private val executor: ScheduledExecutorService,
    private val delayMs: () -> Long,
    private val write: (T) -> Unit,
    private val failed: (Exception) -> Unit = {},
    private val measured: (Long) -> Unit = {},
) {
    constructor(executor: ScheduledExecutorService, delayMs: Long, write: (T) -> Unit, failed: (Exception) -> Unit = {}) :
        this(executor, { delayMs }, write, failed)

    private var pending: T? = null
    private var scheduled: ScheduledFuture<*>? = null
    private var generation = 0L

    @Volatile var failing = false
        private set

    @Synchronized fun submit(text: T) {
        pending = text
        if (scheduled == null) scheduled = executor.schedule(::run, delayMs().coerceIn(0L, 60_000L), TimeUnit.MILLISECONDS)
    }

    @Synchronized fun cancel() { pending = null; generation++ }

    @Synchronized fun flush(): Future<*> {
        scheduled?.cancel(false)
        scheduled = null
        return executor.submit(::run)
    }

    private fun run() {
        val task = synchronized(this) { scheduled = null; pending?.let { it to generation }.also { pending = null } } ?: return
        val started = System.nanoTime()
        try {
            write(task.first)
            failing = false
        } catch (e: Throwable) {
            synchronized(this) { if (pending == null && generation == task.second) pending = task.first }
            if (!failing) {
                failing = true
                failed(e as? Exception ?: java.io.IOException(e))
            }
        } finally {
            measured((System.nanoTime() - started) / 1_000_000)
        }
    }
}

class ProjectSaver(
    val id: String,
    private val store: ProjectStore,
    private val recovery: Recovery,
    failed: (Exception) -> Unit,
    private val executor: ScheduledExecutorService = DiskThread.executor,
) {
    private val writeMs = java.util.concurrent.atomic.AtomicLong(0)
    private fun delay(base: Long) = base + (writeMs.get() * 4).coerceAtMost(2_000L)

    private val project = SaveQueue<Pending>(executor, { delay(SAVE_DELAY_MS) }, { pending ->
        val scene = pending.scene
        try {
            store.save(id, scene)
        } catch (e: Exception) {
            runCatching { recovery.write(id, scene) }
            throw e
        }
        recovery.clear(id)
        if (pending.version) runCatching { store.versions.snapshot(id, scene, SNAPSHOT_GAP_MS) }
    }, failed, { ms -> writeMs.set(ms) })

    private val drafts = SaveQueue<Scene>(executor, { delay(DRAFT_DELAY_MS) }, { scene -> recovery.write(id, scene) }, {}, { ms -> writeMs.set(ms) })

    private data class Pending(val scene: Scene, val version: Boolean)

    init {
        executor.submit {
            runCatching {
                val unanswered = recovery.file(id)
                if (unanswered.isFile && !sameSceneFiles(store.sceneFile(id), unanswered)) store.versions.snapshotFile(id, unanswered)
            }
        }
    }

    val failing: Boolean get() = project.failing

    fun commit(xml: String) = commit(Scene.parse(xml))

    fun commit(scene: Scene, version: Boolean = true) {
        drafts.cancel()
        project.submit(Pending(scene, version))
    }

    fun draft(xml: String) = draft(Scene.parse(xml))

    fun draft(scene: Scene) = drafts.submit(scene)

    fun flush(): Future<*> = project.flush().also { drafts.flush() }

    fun snapshot(scene: Scene): Future<*> = executor.submit { runCatching { store.versions.snapshot(id, scene) } }

    companion object {
        const val SAVE_DELAY_MS = 400L
        const val DRAFT_DELAY_MS = 1000L
        const val SNAPSHOT_GAP_MS = 120_000L
    }
}
