package nodellm.gateway

import nodellm.android.HubHttp
import java.net.InetAddress

/** Regression: HubHttp blocked fewer ranges than PublicHttps (CGNAT 100.64/10 and IPv6 ULA fc00::/7 were allowed). */
fun main() {
    val local = listOf("0.0.0.0", "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.1.1", "224.0.0.1",
        "100.64.0.1", "100.127.255.254", "192.0.0.8", "198.18.0.1", "198.51.100.7", "203.0.113.7",
        "::", "::1", "fe80::1", "ff02::1", "fc00::1", "fd12:3456::1", "fec0::1", "::ffff:127.0.0.1")
    for (value in local) check(HubHttp.isLocalAddress(InetAddress.getByName(value))) { "Hub must refuse $value" }
    for (value in listOf("1.1.1.1", "151.101.1.69", "2606:4700:4700::1111", "2600:9000::1"))
        check(!HubHttp.isLocalAddress(InetAddress.getByName(value))) { "Hub must allow public $value" }
    for (value in listOf("1.1.1.1", "2606:4700:4700::1111"))
        check(PublicAddress.isPublic(InetAddress.getByName(value))) { "public web address $value" }
    for (value in local.filterNot { it.startsWith("::ffff") })
        check(!PublicAddress.isPublic(InetAddress.getByName(value))) { "web must refuse $value" }
    println("Public address checks passed: Hub and web use the same local/public ranges")
}
