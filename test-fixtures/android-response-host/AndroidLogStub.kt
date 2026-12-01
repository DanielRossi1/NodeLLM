package android.util

/** Host stand-in for android.util.Log, so the transport sources compile without the Android SDK. */
object Log {
    fun e(tag: String, message: String): Int = 0
}
