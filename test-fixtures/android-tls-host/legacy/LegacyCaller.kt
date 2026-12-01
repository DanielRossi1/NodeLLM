import nodellm.android.AndroidServer
import nodellm.android.NodeRuntime

/** These call sites compile against the old API, never the candidate constructor declarations. */
fun main() {
    val node = NodeRuntime(listOf("192.0.2.10"))
    val defaultArguments = AndroidServer(node)
    val explicitArguments = AndroidServer(node, node.gateway, 0)
    defaultArguments.stop(); explicitArguments.stop()
    println("Legacy constructor binary calls passed: default and explicit three-argument API")
}
