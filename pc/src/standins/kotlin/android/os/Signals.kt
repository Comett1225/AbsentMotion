package android.os

class CancellationSignal {
    @Volatile var isCanceled = false
        private set
    private var listener: (() -> Unit)? = null
    fun cancel() {
        val run = synchronized(this) {
            if (isCanceled) return
            isCanceled = true
            listener.also { listener = null }
        }
        run?.invoke()
    }
    fun setOnCancelListener(l: OnCancelListener?) {
        val runNow = synchronized(this) {
            val wrapped = l?.let { { it.onCancel() } }
            if (isCanceled) {
                listener = null
                wrapped
            } else {
                listener = wrapped
                null
            }
        }
        runNow?.invoke()
    }
    fun throwIfCanceled() { if (isCanceled) throw OperationCanceledException() }
    fun interface OnCancelListener { fun onCancel() }
}

class OperationCanceledException : RuntimeException()
