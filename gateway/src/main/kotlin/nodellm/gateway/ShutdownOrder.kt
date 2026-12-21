package nodellm.gateway

/**
 * The phases of "Stop node", in the order they run. The declaration order is the contract: the server stops accepting
 * work first, so nothing new is admitted while the rest is wound down; running work is cancelled before the model is
 * unloaded; audio engines go after the model because their queued jobs end with it; usage counters are written last,
 * once no job can still settle tokens.
 */
enum class ShutdownPhase {
    CLOSE_APP, STOP_SERVER, PAUSE_DOWNLOAD, CANCEL_WORK, UNLOAD_MODEL, RELEASE_AUDIO, FLUSH_USAGE
}

object ShutdownOrder {
    /**
     * Runs every phase in order. A phase that throws is reported to [failed] and the next phase still runs: one stuck
     * component must not leave the model or the audio devices held. Errors that end the VM are not swallowed.
     */
    fun run(action: (ShutdownPhase) -> Unit, failed: (ShutdownPhase, Throwable) -> Unit) {
        for (phase in ShutdownPhase.entries) {
            try { action(phase) } catch (error: Throwable) {
                if (error is VirtualMachineError) throw error
                failed(phase, error)
            }
        }
    }
}
