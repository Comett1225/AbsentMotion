package app.absentmotion.ai

import app.absentmotion.desk.DeskOs
import app.absentmotion.pc.engine.DesktopNative

@Volatile private var visionMissing = false

internal fun macSubjects(argb: IntArray, width: Int, height: Int, orientation: Int): ByteArray? {
    if (!DeskOs.mac || visionMissing) return null
    val turn = ((orientation % 360) + 360) % 360
    val sideways = turn == 90 || turn == 270
    val upright = if (turn == 0) argb else IntArray(argb.size) { argb[storedIndex(it, width, height, turn)] }
    val labels = try {
        DesktopNative.subjectLabels(upright, if (sideways) height else width, if (sideways) width else height)
    } catch (_: UnsatisfiedLinkError) {
        visionMissing = true
        null
    } ?: return null
    if (turn == 0) return labels
    val back = ByteArray(labels.size)
    for (i in back.indices) back[storedIndex(i, width, height, turn)] = labels[i]
    return back
}
