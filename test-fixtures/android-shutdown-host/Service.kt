package android.app
open class Service : android.content.Context() {
    open fun stopForeground(flags: Int) {}
    open fun stopSelf() {}
    companion object { const val STOP_FOREGROUND_REMOVE = 1 }
}
