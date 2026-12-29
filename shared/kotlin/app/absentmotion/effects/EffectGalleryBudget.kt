package app.absentmotion.effects

internal object EffectGalleryBudget {
    const val NormalPictures = 16
    const val LowPictures = 8
    const val NormalDownloads = 24
    const val LowDownloads = 6
    const val NormalStillBytes = 8 shl 20
    const val LowStillBytes = 4 shl 20
    const val NormalDecodeSide = 320
    const val LowDecodeSide = 160

    fun lowProfile(totalRamMb: Long, memoryClassMb: Int, lowRam: Boolean): Boolean =
        lowRam || memoryClassMb in 1 until 192 || totalRamMb in 1..4000

    fun previewPictures(low: Boolean): Int = if (low) LowPictures else NormalPictures

    fun pictureDownloads(low: Boolean): Int = if (low) LowDownloads else NormalDownloads

    fun stillCacheBytes(low: Boolean): Int = if (low) LowStillBytes else NormalStillBytes

    fun decodeSide(low: Boolean): Int = if (low) LowDecodeSide else NormalDecodeSide
}

internal fun effectGalleryLow(context: app.absentmotion.platform.Context?): Boolean = runCatching {
    if (context == null) return@runCatching false
    val manager = context.getSystemService(android.app.ActivityManager::class.java)
    val info = manager?.let { android.app.ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
    val totalMb = (info?.totalMem ?: 0L) shr 20
    val low = app.absentmotion.platform.weakComputer() ||
        EffectGalleryBudget.lowProfile(totalMb, manager?.memoryClass ?: 0, manager?.isLowRamDevice == true) ||
        app.absentmotion.library.AppSettings.lighterPreview(context)
    low
}.getOrDefault(false)
