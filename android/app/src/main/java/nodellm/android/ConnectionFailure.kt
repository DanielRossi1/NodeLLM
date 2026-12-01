package nodellm.android

import android.util.Log

/** Logs the exception class only: messages and stack traces can contain request data or file paths. */
internal fun logConnectionFailure(error: Throwable) {
    Log.e("NodeLLM", "Connection failed: ${error.javaClass.name}")
}
