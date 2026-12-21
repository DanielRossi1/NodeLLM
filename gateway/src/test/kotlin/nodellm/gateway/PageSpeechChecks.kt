package nodellm.gateway

import java.util.concurrent.CopyOnWriteArrayList

private class ScriptedSpeaker(var reason: String? = null) : Speaker {
    val spoken = CopyOnWriteArrayList<String>()
    var stops = 0
    var pending: ((String?) -> Unit)? = null
    override val unavailableReason: String? get() = reason
    override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean { spoken += "$text|$language"; pending = done; return true }
    override fun stop() { stops++; pending = null }
}

/** The page's read-aloud goes to the same Speaker as hands-free: queued in order, one at a time, errors reported, cancel silent. */
fun main() {
    // Ordered queue: the second text starts only after the first one is done; every accepted text is reported once.
    run {
        val speaker = ScriptedSpeaker(); val ends = CopyOnWriteArrayList<String>()
        val page = PageSpeech(speaker, finished = { id, problem -> ends += "$id:$problem" })
        check(page.speak(1, "Uno.", "it").ok); check(page.speak(2, "Due.", "it").ok)
        check(speaker.spoken == listOf("Uno.|it")) { "${speaker.spoken}" }
        speaker.pending!!.invoke(null)
        check(speaker.spoken == listOf("Uno.|it", "Due.|it")) { "${speaker.spoken}" }
        speaker.pending!!.invoke(null)
        check(ends == listOf("1:null", "2:null")) { "$ends" }
    }
    // Everything queued while the first text speaks is spoken as one text of the same language, and each id is still reported once.
    run {
        val speaker = ScriptedSpeaker(); val ends = CopyOnWriteArrayList<String>()
        val page = PageSpeech(speaker, finished = { id, problem -> ends += "$id:$problem" })
        page.speak(1, "Ciao!", "it"); page.speak(2, "Due.", "it"); page.speak(3, "Tre.", "it"); page.speak(4, "Four.", "en"); page.speak(5, "Five.", "en")
        check(speaker.spoken == listOf("Ciao!|it"))
        speaker.pending!!.invoke(null)
        check(speaker.spoken == listOf("Ciao!|it", "Due. Tre.|it") && ends == listOf("1:null")) { "${speaker.spoken} $ends" }
        speaker.pending!!.invoke(null)
        check(speaker.spoken.last() == "Four. Five.|en" && ends == listOf("1:null", "2:null", "3:null")) { "${speaker.spoken} $ends" }
        speaker.pending!!.invoke(null)
        check(ends.size == 5 && ends.all { it.endsWith(":null") })
    }
    // With a coalescing window a burst of sentences reaches the voice as one text, started after the window; cancel inside the window speaks nothing.
    run {
        val speaker = ScriptedSpeaker(); val ends = CopyOnWriteArrayList<String>()
        val page = PageSpeech(speaker, 80, finished = { id, problem -> ends += "$id:$problem" })
        page.speak(1, "Ciao!", "it"); page.speak(2, "Una frase.", "it"); page.speak(3, "Ancora.", "it")
        check(speaker.spoken.isEmpty()) { "nothing starts inside the window" }
        Thread.sleep(300)
        check(speaker.spoken == listOf("Ciao! Una frase. Ancora.|it")) { "${speaker.spoken}" }
        speaker.pending!!.invoke(null)
        check(ends == listOf("1:null", "2:null", "3:null")) { "$ends" }
        page.speak(4, "Quattro.", null); page.cancel(); Thread.sleep(300)
        check(speaker.spoken.size == 1 && ends.size == 3) { "cancel inside the window: ${speaker.spoken} $ends" }
        page.speak(5, "Cinque.", null); Thread.sleep(300)
        check(speaker.spoken.last() == "Cinque.|null") { "speech works again after a cancel: ${speaker.spoken}" }
    }
    // No voice at all: the page gets the owner's message and nothing is queued.
    run {
        val speaker = ScriptedSpeaker(Speaker.NO_VOICE)
        val page = PageSpeech(speaker, finished = { _, _ -> error("nothing was accepted") })
        val result = page.speak(1, "Ciao.", null)
        check(!result.ok && result.problem == "No voice model is active. Install one in Models.")
        check(speaker.spoken.isEmpty())
    }
    // A problem ends the running text and the queued ones with the same reason; later speech is not affected.
    run {
        val speaker = ScriptedSpeaker(); val ends = CopyOnWriteArrayList<String>()
        val page = PageSpeech(speaker, finished = { id, problem -> ends += "$id:$problem" })
        page.speak(1, "A.", null); page.speak(2, "B.", null); page.speak(3, "C.", null)
        speaker.pending!!.invoke("The voice failed.")
        check(ends == listOf("1:The voice failed.", "2:The voice failed.", "3:The voice failed.")) { "$ends" }
        check(speaker.spoken.size == 1)
        page.speak(4, "D.", null)
        check(speaker.spoken.size == 2)
    }
    // Cancel stops the speaker, drops the queue and reports nothing, even if the old done arrives late.
    run {
        val speaker = ScriptedSpeaker(); val ends = CopyOnWriteArrayList<String>()
        val page = PageSpeech(speaker, finished = { id, problem -> ends += "$id:$problem" })
        page.speak(1, "A.", null); page.speak(2, "B.", null)
        val late = speaker.pending!!
        page.cancel()
        late(null)
        check(speaker.stops == 1 && ends.isEmpty() && speaker.spoken.size == 1) { "$ends ${speaker.spoken}" }
    }
    // The app voice is preferred exactly as in hands-free: ChoiceSpeaker sends the page's text to the primary speaker.
    run {
        val primary = ScriptedSpeaker(); val fallback = ScriptedSpeaker(Speaker.NO_VOICE)
        val page = PageSpeech(ChoiceSpeaker(primary, { true }, fallback), finished = { _, _ -> })
        check(page.speak(1, "Ciao.", "it").ok)
        check(primary.spoken == listOf("Ciao.|it") && fallback.spoken.isEmpty())
        val none = ScriptedSpeaker(Speaker.NO_VOICE)
        val silent = PageSpeech(ChoiceSpeaker(none, { false }, ScriptedSpeaker(Speaker.NO_VOICE)), finished = { _, _ -> })
        check(silent.speak(1, "Ciao.", null).problem == Speaker.NO_VOICE)
    }
    println("PageSpeechChecks OK")
}
