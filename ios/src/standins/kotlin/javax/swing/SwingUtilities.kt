package javax.swing

object SwingUtilities {
    fun invokeLater(block: () -> Unit) = app.absentmotion.ios.Main.post(block)
    fun isEventDispatchThread(): Boolean = app.absentmotion.ios.Main.isMain
}
