package nodellm.gateway

/** A server that cannot start (port in use) must not stop the remembered model from being restored. */
fun main() {
    // Normal start: the server starts, then the model restore runs knowing the server is up.
    var restoredWith: Boolean? = null
    check(ServiceStartup.run({ true }, { error("no failure expected") }, { restoredWith = it }) == ServiceStartup.ServerResult.STARTED && restoredWith == true)

    // Port in use: the failure is reported once and the model is still restored.
    var reported: Exception? = null; restoredWith = null
    val result = ServiceStartup.run({ throw java.net.BindException("Address already in use") }, { reported = it }, { restoredWith = it })
    check(result == ServiceStartup.ServerResult.FAILED) { "result $result" }
    check(reported is java.net.BindException) { "reported $reported" }
    check(restoredWith == false) { "the model must be restored even without a server" }

    // Stopped meanwhile: nothing else starts.
    restoredWith = null
    check(ServiceStartup.run({ false }, { error("not a failure") }, { restoredWith = it }) == ServiceStartup.ServerResult.SKIPPED && restoredWith == null)
    println("Service startup checks passed: server failure is reported, the model restore still runs, a stopped service starts nothing")
}
