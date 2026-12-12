package app.absentmotion.export

import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import app.absentmotion.R
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ThermalLevel { Normal, Warm, Hot, Critical }

data class ThermalState(
    val level: ThermalLevel = ThermalLevel.Normal,
    val status: Int = 0,
    val headroom: Float = Float.NaN,
    val batteryCelsius: Float = Float.NaN,
) {
    val message: UiText? get() = thermalMessage(level)
}

internal fun thermalLevel(status: Int, headroom: Float, batteryCelsius: Float): ThermalLevel {
    fun over(value: Float, limit: Float) = !value.isNaN() && value >= limit
    return when {
        status >= PowerManager.THERMAL_STATUS_CRITICAL || over(batteryCelsius, 49f) || (status >= PowerManager.THERMAL_STATUS_SEVERE && over(batteryCelsius, 46f)) -> ThermalLevel.Critical
        status >= PowerManager.THERMAL_STATUS_SEVERE || (status >= PowerManager.THERMAL_STATUS_MODERATE && over(batteryCelsius, 45f)) || (status <= 0 && over(batteryCelsius, 46f)) -> ThermalLevel.Hot
        status == PowerManager.THERMAL_STATUS_MODERATE || (status >= PowerManager.THERMAL_STATUS_LIGHT && over(headroom, 1.0f)) || over(batteryCelsius, 43f) -> ThermalLevel.Warm
        else -> ThermalLevel.Normal
    }
}

internal fun thermalMessage(level: ThermalLevel): UiText? = when (level) {
    ThermalLevel.Normal -> null
    ThermalLevel.Warm -> txt(R.string.export_thermal_warm)
    ThermalLevel.Hot -> txt(R.string.export_thermal_hot)
    ThermalLevel.Critical -> txt(R.string.export_thermal_critical)
}

internal fun exportThermalPauseMs(basePauseMs: Long, workNs: Long): Long {
    if (basePauseMs <= 0L) return 0L
    val workMs = workNs / 1_000_000L
    if (workMs < 4L) return 0L
    return if (basePauseMs >= 50L) minOf(basePauseMs, (workMs * 2L).coerceAtLeast(4L))
    else minOf(basePauseMs, (workMs / 2L).coerceAtLeast(1L))
}

internal fun pauseMs(level: ThermalLevel): Long = when (level) {
    ThermalLevel.Normal -> 0
    ThermalLevel.Warm -> 0
    ThermalLevel.Hot -> 15
    ThermalLevel.Critical -> 80
}

private const val HEADROOM_INTERVAL_MS = 12_000L

class ThermalMonitor private constructor(context: Context) {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flow = MutableStateFlow(ThermalState())
    private var users = 0
    private var poll: Job? = null
    private var listener: Any? = null
    private var lastHeadroomAt = 0L
    private var cachedHeadroom = Float.NaN
    private var hotStreak = 0

    val state: StateFlow<ThermalState> = flow.asStateFlow()

    @Volatile var forced: ThermalLevel? = null

    @Synchronized fun refresh(): ThermalState {
        val status = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
        val now = System.currentTimeMillis()
        val headroom = if (Build.VERSION.SDK_INT >= 30) {
            if (now - lastHeadroomAt >= HEADROOM_INTERVAL_MS) {
                lastHeadroomAt = now
                cachedHeadroom = runCatching { power?.getThermalHeadroom(10) ?: Float.NaN }.getOrDefault(Float.NaN).takeUnless { it.isNaN() } ?: cachedHeadroom
            }
            cachedHeadroom
        } else Float.NaN
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f } ?: Float.NaN
        val raw = thermalLevel(status, headroom, battery)
        val sustained = when {
            raw >= ThermalLevel.Critical && status >= PowerManager.THERMAL_STATUS_CRITICAL -> { hotStreak = 2; raw }
            raw >= ThermalLevel.Hot -> {
                hotStreak++
                if (hotStreak >= 2) raw else ThermalLevel.Warm
            }
            else -> { hotStreak = 0; raw }
        }
        val level = forced ?: sustained
        return ThermalState(level, status, headroom, battery).also { flow.value = it }
    }

    @Synchronized fun start() {
        if (users++ > 0) return
        if (Build.VERSION.SDK_INT >= 29) power?.addThermalStatusListener(app.mainExecutor, PowerManager.OnThermalStatusChangedListener { refresh() }.also { listener = it })
        poll = scope.launch {
            while (isActive) {
                refresh()
                delay(2000)
            }
        }
    }

    @Synchronized fun stop() {
        if (users == 0 || --users > 0) return
        if (Build.VERSION.SDK_INT >= 29) (listener as? PowerManager.OnThermalStatusChangedListener)?.let { power?.removeThermalStatusListener(it) }
        listener = null
        poll?.cancel()
        poll = null
    }

    fun pauseMs(): Long = pauseMs(forced ?: flow.value.level)

    val hot: Boolean get() = (forced ?: flow.value.level) >= ThermalLevel.Hot

    companion object {
        @Volatile private var instance: ThermalMonitor? = null

        fun of(context: Context): ThermalMonitor =
            instance ?: synchronized(this) { instance ?: ThermalMonitor(context).also { instance = it } }
    }
}
