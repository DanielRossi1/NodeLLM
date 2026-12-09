package nodellm.android

/** Host stand-in for the Android thread-priority adapter (android.os.Process is not on the JVM). */
object BackgroundThreads { fun lower() {} }
