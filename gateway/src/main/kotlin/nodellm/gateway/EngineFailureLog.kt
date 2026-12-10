package nodellm.gateway

/** Logs an unexpected failure behind a generic 503 so a defect does not disappear: class and origin only, never the message or any input. */
internal object EngineFailureLog {
    fun unexpected(where: String, error: Throwable) {
        val origin = error.stackTrace.firstOrNull()?.let { " at ${it.className}.${it.methodName}:${it.lineNumber}" }.orEmpty()
        System.err.println("NodeLLM $where failed: ${error.javaClass.name}$origin")
    }
}
