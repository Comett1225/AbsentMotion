package app.absentmotion.export

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.absentmotion.R
import app.absentmotion.i18n.inAppLanguage

open class BackgroundRun internal constructor(private val service: Class<out RunService>, @StringRes internal val doneText: Int, @StringRes internal val failText: Int) {
    @Volatile var progress = 0f
    @Volatile var visible = true
    @Volatile internal var title = R.string.export_running
    @Volatile internal var running = false
    @Volatile internal var outcome: Boolean? = null
    @Volatile internal var startedAt = 0L
    @Volatile private var stop: (() -> Unit)? = null
    @Volatile private var stopped = false
    @Volatile internal var serviceGone = false

    fun begin(context: Context, @StringRes title: Int, stop: () -> Unit) {
        this.title = title
        this.stop = stop
        progress = 0f
        outcome = null
        stopped = false
        running = true
        serviceGone = false
        startedAt = android.os.SystemClock.elapsedRealtime()
        try {
            ContextCompat.startForegroundService(context, Intent(context, service))
        } catch (e: Exception) {
            android.util.Log.w("AMExport", "the work runs without its notification", e)
            if (Build.VERSION.SDK_INT >= 31 && e is android.app.ForegroundServiceStartNotAllowedException) {
                stop()
                end(null)
            }
        }
    }

    fun resumeService(context: Context) {
        if (!running || !serviceGone) return
        serviceGone = false
        try {
            ContextCompat.startForegroundService(context, Intent(context, service))
        } catch (e: Exception) {
            android.util.Log.w("AMExport", "the work runs without its notification", e)
        }
    }

    fun end(done: Boolean?) {
        outcome = done ?: if (stopped || visible) null else false
        stop = null
        running = false
        ended()
    }

    internal open fun ended() {}

    internal fun cancel() {
        stopped = true
        stop?.invoke()
    }
}

object ExportRun : BackgroundRun(ExportService::class.java, R.string.export_notify_done, R.string.export_notify_failed) {
    override fun ended() = ExportEngine.ended()
}

object DownloadRun : BackgroundRun(DownloadService::class.java, R.string.downloader_notify_done, R.string.downloader_notify_failed)

object ImportRun : BackgroundRun(ImportService::class.java, R.string.import_notify_done, R.string.import_notify_failed)

internal fun timeLeft(context: Context, elapsedMs: Long, fraction: Float): String? {
    if (fraction < 0.03f || fraction >= 1f || elapsedMs < 3000L) return null
    val seconds = (elapsedMs * (1f - fraction) / fraction / 1000f).toLong()
    return if (seconds < 60) context.getString(R.string.speed_reverse_seconds_left, maxOf(1L, (seconds + 4) / 5 * 5).toString())
    else context.getString(R.string.speed_reverse_minutes_left, ((seconds + 30) / 60).toString())
}

object ExportEngine {
    private var orphan: app.absentmotion.engine.EngineThread? = null
    private var used: app.absentmotion.engine.EngineThread? = null

    @Synchronized fun exporting(engine: app.absentmotion.engine.EngineThread) { used = engine }

    @Synchronized fun release(engine: app.absentmotion.engine.EngineThread) {
        if (!ExportRun.running || (used ?: orphan ?: engine) !== engine) return engine.close()
        if (orphan !== engine) orphan?.close()
        orphan = engine
    }

    @Synchronized internal fun ended() {
        orphan?.close()
        orphan = null
        used = null
    }
}

internal class NotifyAsk(
    private val sdk: Int, private val granted: () -> Boolean, private val asked: () -> Boolean, private val remember: () -> Unit, private val ask: () -> Unit,
) {
    private var again: (() -> Unit)? = null

    fun ready(retry: () -> Unit): Boolean {
        if (sdk < 33 || granted() || asked()) return true
        remember()
        again = retry
        ask()
        return false
    }

    fun answered() {
        again?.let { again = null; it() }
    }
}

open class RunService internal constructor(private val run: BackgroundRun, private val notificationId: Int, private val type: () -> Int) : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { update() }
    private var shown = -1
    private var titled = 0
    private var lock: PowerManager.WakeLock? = null
    private var lockAt = 0L

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ActionCancel) {
            run.cancel()
            if (!run.running) {
                NotificationManagerCompat.from(this).cancel(notificationId)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val channel = NotificationChannelCompat.Builder(Channel, NotificationManagerCompat.IMPORTANCE_LOW).setName(getString(R.string.export_notify_channel)).build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
        shown = percent()
        titled = run.title
        try {
            val notification = progressNotification(shown)
            if (Build.VERSION.SDK_INT >= 29) startForeground(notificationId, notification, type()) else startForeground(notificationId, notification)
        } catch (e: Exception) {
            android.util.Log.w("AMExport", "the export runs without its notification", e)
            stopSelf()
            return START_NOT_STICKY
        }
        keepAwake(force = true)
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TickMs)
        return START_NOT_STICKY
    }

    private fun percent() = (run.progress * 100).toInt().coerceIn(0, 100)

    private fun update() {
        if (!run.running) return finish()
        keepAwake(force = false)
        val now = percent()
        val left = timeLeft(this, android.os.SystemClock.elapsedRealtime() - run.startedAt, run.progress)
        if (now != shown || run.title != titled || left != leftShown) {
            shown = now
            titled = run.title
            post(progressNotification(now))
        }
        handler.postDelayed(tick, TickMs)
    }

    private fun keepAwake(force: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        val held = lock?.isHeld == true
        if (!force && held && now - lockAt < WakeRenewMs) return
        val wake = lock ?: runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "absentmotion:export").apply { setReferenceCounted(false) }
        }.onFailure { android.util.Log.w("AMExport", "could not create export wake lock", it) }.getOrNull() ?: return
        lock = wake
        runCatching {
            wake.acquire(WakeMs)
            lockAt = now
        }.onFailure { android.util.Log.w("AMExport", "could not renew export wake lock", it) }
    }

    private fun unlock() {
        lock?.takeIf { it.isHeld }?.release()
        lock = null
    }

    private fun finish() {
        unlock()
        val outcome = run.outcome
        if (outcome == null || run.visible) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            post(NotificationCompat.Builder(this, Channel).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(when {
                    outcome -> run.doneText
                    run.title == R.string.export_running_ai_smooth -> R.string.ai_smooth_download_failed
                    else -> run.failText
                }))
                .setContentIntent(openApp()).setAutoCancel(true).build())
        }
        stopSelf()
    }

    private fun post(notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(this).notify(notificationId, notification)
        } catch (e: SecurityException) {
            android.util.Log.w("AMExport", "notifications are off", e)
        }
    }

    private var leftShown: String? = null

    private fun progressNotification(percent: Int) = NotificationCompat.Builder(this, Channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(run.title))
        .setContentText(java.text.NumberFormat.getPercentInstance().format(percent / 100.0).let { text ->
            timeLeft(this, android.os.SystemClock.elapsedRealtime() - run.startedAt, run.progress).also { leftShown = it }?.let { "$text \u00B7 $it" } ?: text
        })
        .setProgress(100, percent, false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openApp())
        .addAction(0, getString(R.string.cancel),
            PendingIntent.getService(this, notificationId, Intent(this, javaClass).setAction(ActionCancel), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .build()

    private fun openApp(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handler.removeCallbacks(tick)
        if (run.running && run.visible) {
            run.serviceGone = true
            unlock()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        if (run.running) {
            run.cancel()
            run.outcome = false
        }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        unlock()
        super.onDestroy()
    }

    internal companion object {
        const val Channel = "export"
        const val ActionCancel = "app.absentmotion.export.CANCEL"
        const val TickMs = 500L
        const val WakeMs = 10L * 60 * 1000
        const val WakeRenewMs = 5L * 60 * 1000

        fun mediaType(): Int =
            if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        fun dataType(): Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }
}

class ExportService : RunService(ExportRun, 7101, { RunService.mediaType() })

class DownloadService : RunService(DownloadRun, 7102, { RunService.dataType() })

class ImportService : RunService(ImportRun, 7103, { RunService.dataType() })
