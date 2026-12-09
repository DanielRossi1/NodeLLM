package nodellm.core

/** Keeps the screen on only while a stream is active, plus [graceMillis] after the last one ends (so a quick follow-up needs no wake). */
class KeepAwakeGrace(private val graceMillis: Long = GRACE_MILLIS) {
    private var lastActive = Long.MIN_VALUE

    @Synchronized fun keepOn(active: Boolean, nowMillis: Long): Boolean {
        if (active) lastActive = nowMillis
        return lastActive != Long.MIN_VALUE && nowMillis - lastActive <= graceMillis
    }

    companion object { const val GRACE_MILLIS = 15_000L }
}
