package nodellm.gateway

/**
 * Start-up of the node service: the HTTPS server and the model restore are independent. The phone's own chat reaches the
 * engine without the server, so a server that cannot start (port in use, no TLS identity) must not leave the master
 * without the remembered model.
 */
object ServiceStartup {
    /** What happened to the server step; the restore step has its own reporting. */
    enum class ServerResult { STARTED, FAILED, SKIPPED }

    /**
     * [startServer] returns false when the service was stopped meanwhile: nothing more starts then. A server failure is
     * given to [serverFailed]; the restore runs either way unless the service stopped.
     */
    fun run(startServer: () -> Boolean, serverFailed: (Exception) -> Unit, restoreModel: (serverRunning: Boolean) -> Unit): ServerResult {
        val running = try {
            if (!startServer()) return ServerResult.SKIPPED
            true
        } catch (error: Exception) { serverFailed(error); false }
        restoreModel(running)
        return if (running) ServerResult.STARTED else ServerResult.FAILED
    }
}
