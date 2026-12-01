package nodellm.android

/**
 * Decides whether a WebView renderer that died may be replaced by a fresh one. At most [maximum] crashes may happen in
 * [windowMillis]; a further crash in that window answers false, so the native error screen replaces a crash loop.
 */
class RendererCrashPolicy(private val maximum: Int = 3, private val windowMillis: Long = 60_000,
                          private val clock: () -> Long = System::currentTimeMillis) {
    private val crashes = ArrayDeque<Long>()

    /** Records a crash now; true when the page may reload. */
    @Synchronized fun allowReload(): Boolean {
        val now = clock()
        while (crashes.isNotEmpty() && now - crashes.first() > windowMillis) crashes.removeFirst()
        crashes.addLast(now)
        return crashes.size <= maximum
    }

    /** Forgets earlier crashes; used when the owner asks for a reload from the error screen. */
    @Synchronized fun reset() = crashes.clear()
}
