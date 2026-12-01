package android.util

/** Host stand-in only: messages are discarded; the production call sites do not depend on logging output. */
object Log { @JvmStatic fun w(tag: String, message: String): Int = 0; @JvmStatic fun i(tag: String, message: String): Int = 0 }
