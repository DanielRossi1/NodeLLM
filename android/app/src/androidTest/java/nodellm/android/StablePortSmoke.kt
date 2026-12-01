package nodellm.android

import android.content.Intent

object StablePortSmoke {
    fun check(node: NodeRuntime): Map<String, Any> {
        val before = node.server!!.listeningPort
        check(before == node.serverPort)
        node.context.stopService(Intent(node.context, NodeService::class.java))
        fun await(ready: () -> Boolean) {
            val deadline = System.nanoTime() + 30_000_000_000L
            while (!ready()) { check(System.nanoTime() < deadline) { node.status }; Thread.sleep(100) }
        }
        await { node.server == null }
        node.context.startForegroundService(Intent(node.context, NodeService::class.java))
        await { node.server != null }
        val after = node.server!!.listeningPort
        check(before == after) { "HTTPS port changed after restart" }
        return mapOf("before" to before, "after" to after, "stableAfterServiceRestart" to true)
    }
}
