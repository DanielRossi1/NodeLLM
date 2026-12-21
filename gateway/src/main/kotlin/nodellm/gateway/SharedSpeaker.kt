package nodellm.gateway

/**
 * One voice for two users: the hands-free answer ([handsFree]) and the page's read-aloud ([page]) share [core], so the phone has a single audio output
 * owner and the two can never play at once. The hands-free answer takes precedence: it stops a running read-aloud (which is then reported finished
 * with [PREEMPTED], so the page does not wait for it), and a read-aloud that arrives while the hands-free answer speaks is refused the same way.
 * [Speaker.stop] of one lane never stops the other lane's speech.
 */
class SharedSpeaker(private val core: Speaker) {
    private val lock = Any()
    private var pageDone: ((String?) -> Unit)? = null
    private var handsFreeSpeaking = false

    val handsFree: Speaker = object : Speaker {
        override val unavailableReason: String? get() = core.unavailableReason

        override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean {
            val preempted = synchronized(lock) { handsFreeSpeaking = true; pageDone.also { pageDone = null } }
            core.stop() // also stops a platform voice the core is not about to use
            preempted?.invoke(PREEMPTED)
            var accepted = false
            try {
                accepted = core.speak(text, language) { problem -> synchronized(lock) { handsFreeSpeaking = false }; done(problem) }
            } finally { if (!accepted) synchronized(lock) { handsFreeSpeaking = false } }
            return accepted
        }

        override fun stream(language: String?, done: (String?) -> Unit): SpeechStream? {
            val preempted = synchronized(lock) { handsFreeSpeaking = true; pageDone.also { pageDone = null } }
            core.stop()
            preempted?.invoke(PREEMPTED)
            var opened: SpeechStream? = null
            try {
                opened = core.stream(language) { problem -> synchronized(lock) { handsFreeSpeaking = false }; done(problem) }
            } finally { if (opened == null) synchronized(lock) { handsFreeSpeaking = false } }
            return opened
        }

        override fun stop() { synchronized(lock) { handsFreeSpeaking = false }; core.stop() }
    }

    val page: Speaker = object : Speaker {
        override val unavailableReason: String? get() = core.unavailableReason

        override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean {
            val wrapped = arrayOfNulls<(String?) -> Unit>(1)
            wrapped[0] = { problem -> synchronized(lock) { if (pageDone === wrapped[0]) pageDone = null }; done(problem) }
            val refused = synchronized(lock) { if (handsFreeSpeaking) true else { pageDone = wrapped[0]; false } }
            if (refused) { done(PREEMPTED); return true }
            val accepted = try { core.speak(text, language, wrapped[0]!!) } catch (error: Throwable) { synchronized(lock) { if (pageDone === wrapped[0]) pageDone = null }; throw error }
            if (!accepted) synchronized(lock) { if (pageDone === wrapped[0]) pageDone = null }
            return accepted
        }

        /** Stops the read-aloud only: a hands-free answer that is speaking keeps going. */
        override fun stop() {
            val own = synchronized(lock) { if (handsFreeSpeaking) false else { pageDone = null; true } }
            if (own) core.stop()
        }
    }

    companion object {
        const val PREEMPTED = "The hands-free answer is speaking."
    }
}
