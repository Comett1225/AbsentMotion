package android.app

open class Activity : android.content.Context() {
    fun finish() = Unit
    fun recreate() = Unit
    fun shouldShowRequestPermissionRationale(permission: String): Boolean = false
}

class ApplicationExitInfo private constructor() {
    val reason: Int get() = REASON_UNKNOWN
    val processName: String get() = ""
    val pid: Int get() = 0
    val timestamp: Long get() = 0
    val description: String? get() = null
    val status: Int get() = 0
    val importance: Int get() = 0
    val pss: Long get() = 0
    val rss: Long get() = 0
    val processStateSummary: ByteArray? get() = null
    val traceInputStream: java.io.InputStream? get() = null

    companion object {
        const val REASON_UNKNOWN = 0
        const val REASON_EXIT_SELF = 1
        const val REASON_SIGNALED = 2
        const val REASON_LOW_MEMORY = 3
        const val REASON_CRASH = 4
        const val REASON_CRASH_NATIVE = 5
        const val REASON_ANR = 6
        const val REASON_INITIALIZATION_FAILURE = 7
        const val REASON_PERMISSION_CHANGE = 8
        const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
        const val REASON_USER_REQUESTED = 10
        const val REASON_USER_STOPPED = 11
        const val REASON_DEPENDENCY_DIED = 12
        const val REASON_OTHER = 13
        const val REASON_FREEZER = 14
        const val REASON_PACKAGE_STATE_CHANGE = 15
        const val REASON_PACKAGE_UPDATED = 16
    }
}
