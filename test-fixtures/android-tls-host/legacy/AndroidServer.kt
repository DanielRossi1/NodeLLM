package nodellm.android

import nodellm.gateway.Gateway

/** Compile-only historical API. Runtime classpath must load the real server before this jar. */
class AndroidServer(node: NodeRuntime, gateway: Gateway = node.gateway, port: Int = node.serverPort) {
    fun stop(): Unit = error("Compile-only API stub must never run")
}
