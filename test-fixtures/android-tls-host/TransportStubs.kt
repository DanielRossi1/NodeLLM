package nodellm.android

import java.io.InputStream
import nodellm.gateway.Gateway

class NodeRuntime(var ips: List<String>) {
    var server: AndroidServer? = null
    val gateway = Gateway()
    val serverPort = 0
    val context = TestContext()
    fun addresses() = ips
}
class TestContext { val assets = TestAssets() }
class TestAssets { fun open(name: String): InputStream = error("Asset path unused: $name") }
