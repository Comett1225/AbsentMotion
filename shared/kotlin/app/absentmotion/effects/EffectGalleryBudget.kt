package app.absentmotion.effects

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

enum class MemoryProfile(val stored: String) {
    Auto("auto"), Low("low"), Normal("normal");

    companion object {
        fun parse(value: String?): MemoryProfile = entries.firstOrNull { it.stored == value || it.name.equals(value, true) } ?: Auto
    }
}

internal object EffectGalleryBudget {
    const val NormalStillBytes = 8 shl 20
    const val LowStillBytes = 4 shl 20
    const val NormalDecodeSide = 320
    const val LowDecodeSide = 160
    const val NormalPictureCacheBytes = 4 shl 20
    const val LowPictureCacheBytes = 1 shl 20
    const val NormalPictureDownloads = 6
    const val LowPictureDownloads = 2
    const val NormalPreviewPictures = 6
    const val LowPreviewPictures = 2
    const val NormalPreviewEngines = 2
    const val LowPreviewEngines = 1
    const val Key = "memoryProfile"

    fun lowProfile(totalRamMb: Long, memoryClassMb: Int, lowRam: Boolean): Boolean =
        lowRam || memoryClassMb in 1 until 192 || totalRamMb in 1..4000

    fun autoProfile(totalRamMb: Long, memoryClassMb: Int, lowRam: Boolean, weakComputer: Boolean, lighterPreview: Boolean): MemoryProfile =
        if (weakComputer || lighterPreview || lowProfile(totalRamMb, memoryClassMb, lowRam)) MemoryProfile.Low else MemoryProfile.Normal

    fun resolveProfile(choice: MemoryProfile, totalRamMb: Long, memoryClassMb: Int, lowRam: Boolean, weakComputer: Boolean, lighterPreview: Boolean): MemoryProfile = when (choice) {
        MemoryProfile.Low -> MemoryProfile.Low
        MemoryProfile.Normal -> MemoryProfile.Normal
        MemoryProfile.Auto -> autoProfile(totalRamMb, memoryClassMb, lowRam, weakComputer, lighterPreview)
    }

    fun active(choice: MemoryProfile): MemoryProfile = if (choice == MemoryProfile.Low) MemoryProfile.Low else MemoryProfile.Normal

    fun stillCacheBytes(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowStillBytes else NormalStillBytes
    fun decodeSide(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowDecodeSide else NormalDecodeSide
    fun pictureCacheBytes(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowPictureCacheBytes else NormalPictureCacheBytes
    fun pictureDownloads(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowPictureDownloads else NormalPictureDownloads
    fun previewPictures(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowPreviewPictures else NormalPreviewPictures
    fun previewEngines(profile: MemoryProfile): Int = if (profile == MemoryProfile.Low) LowPreviewEngines else NormalPreviewEngines

    fun savedProfile(prefs: android.content.SharedPreferences?): MemoryProfile = MemoryProfile.parse(prefs?.getString(Key, null))

    fun saveProfile(prefs: android.content.SharedPreferences?, profile: MemoryProfile) {
        val edit = prefs?.edit() ?: return
        if (profile == MemoryProfile.Auto) edit.remove(Key) else edit.putString(Key, profile.stored)
        edit.apply()
    }
}

internal object EffectGalleryProfileSignal {
    var revision by mutableIntStateOf(0)
        private set

    fun changed() { revision++ }
}

internal data class GalleryDevice(val totalRamMb: Long = 0L, val memoryClassMb: Int = 0, val lowRam: Boolean = false)

internal fun effectGalleryDevice(context: app.absentmotion.platform.Context?): GalleryDevice = runCatching {
    if (context == null) return@runCatching GalleryDevice()
    val manager = context.getSystemService(android.app.ActivityManager::class.java)
    val info = manager?.let { android.app.ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
    GalleryDevice(
        totalRamMb = (info?.totalMem ?: 0L) shr 20,
        memoryClassMb = manager?.memoryClass ?: 0,
        lowRam = manager?.isLowRamDevice == true,
    )
}.getOrDefault(GalleryDevice())

internal fun effectGalleryChoice(context: app.absentmotion.platform.Context?): MemoryProfile = runCatching {
    if (context == null) MemoryProfile.Auto else app.absentmotion.library.AppSettings.memoryProfile(context)
}.getOrDefault(MemoryProfile.Auto)

internal fun effectGalleryActiveProfile(context: app.absentmotion.platform.Context?): MemoryProfile = runCatching {
    if (context == null) return@runCatching MemoryProfile.Normal
    val device = effectGalleryDevice(context)
    EffectGalleryBudget.resolveProfile(
        effectGalleryChoice(context),
        device.totalRamMb, device.memoryClassMb, device.lowRam,
        app.absentmotion.platform.weakComputer(),
        app.absentmotion.library.AppSettings.lighterPreview(context),
    )
}.getOrDefault(MemoryProfile.Normal)

internal fun effectGalleryLow(context: app.absentmotion.platform.Context?): Boolean =
    effectGalleryActiveProfile(context) == MemoryProfile.Low

internal fun effectGalleryWeakDevice(context: app.absentmotion.platform.Context?): Boolean = runCatching {
    val device = effectGalleryDevice(context)
    EffectGalleryBudget.autoProfile(device.totalRamMb, device.memoryClassMb, device.lowRam, app.absentmotion.platform.weakComputer(), false) == MemoryProfile.Low
}.getOrDefault(false)

private val effectPreviewSlots = kotlinx.coroutines.sync.Semaphore(EffectGalleryBudget.NormalPreviewEngines)

internal suspend fun <T> withEffectPreviewSlot(profile: MemoryProfile, block: suspend () -> T): T {
    val permits = (EffectGalleryBudget.NormalPreviewEngines - EffectGalleryBudget.previewEngines(profile) + 1)
        .coerceIn(1, EffectGalleryBudget.NormalPreviewEngines)
    var taken = 0
    try {
        while (taken < permits) {
            effectPreviewSlots.acquire()
            taken++
        }
        return block()
    } finally {
        repeat(taken) { effectPreviewSlots.release() }
    }
}
