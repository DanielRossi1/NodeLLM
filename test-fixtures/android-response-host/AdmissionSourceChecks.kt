import nodellm.android.ConnectionAdmission
import nodellm.android.ConnectionLimits
import java.net.InetAddress

/** Regression: IPv6 sources were counted by exact address, so one /64 could hold every worker (audit 2026-12-13). */
fun admissionSourceChecks() {
    val admission = ConnectionAdmission()
    val sameNetwork = (1..8).map { InetAddress.getByName("2001:db8::$it") }
    val admitted = sameNetwork.count { admission.tryAcquire(it) }
    check(admitted <= ConnectionLimits.CONNECTIONS_PER_ADDRESS) {
        "8 addresses in 2001:db8::/64 were admitted $admitted times; one /64 may hold at most ${ConnectionLimits.CONNECTIONS_PER_ADDRESS}"
    }
    check(admission.tryAcquire(InetAddress.getByName("127.0.0.1"))) { "IPv4 loopback must be admitted while a /64 is busy" }
    check(admission.tryAcquire(InetAddress.getByName("::1"))) { "IPv6 loopback must be admitted while a /64 is busy" }
    val fresh = ConnectionAdmission()
    sameNetwork.take(ConnectionLimits.CONNECTIONS_PER_ADDRESS).forEach { check(fresh.tryAcquire(it)) }
    check(fresh.tryAcquire(InetAddress.getByName("2001:db9::1"))) { "another /64 must still be admitted" }
    println("Admission source checks passed: one IPv6 /64 holds at most ${ConnectionLimits.CONNECTIONS_PER_ADDRESS} workers, loopback admitted")
}
