package android.os
object Process {
    fun myPid(): Int = 123
    fun killProcess(pid: Int) { nodellm.android.Observed.kills.incrementAndGet(); nodellm.android.Observed.finished.countDown() }
}
