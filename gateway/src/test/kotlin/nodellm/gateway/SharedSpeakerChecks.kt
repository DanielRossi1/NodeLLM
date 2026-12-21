package nodellm.gateway

/** One shared voice: the hands-free answer preempts a read-aloud and is never stopped by it; a read-aloud during the answer is refused, not queued forever. */
private class RecordingSpeaker : Speaker {
    val log = ArrayList<String>()
    var pending: ((String?) -> Unit)? = null
    override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean { log += "speak:$text"; pending = done; return true }
    override fun stop() { log += "stop"; pending = null } // like the real speakers: no done after stop
}

fun main() {
    // Hands-free preempts a running read-aloud: the core is stopped, the page is told once, then the answer speaks.
    run {
        val core = RecordingSpeaker(); val shared = SharedSpeaker(core)
        val page = ArrayList<String?>(); val handsFree = ArrayList<String?>()
        check(shared.page.speak("page", null) { page += it })
        check(shared.handsFree.speak("answer", null) { handsFree += it })
        check(core.log == listOf("speak:page", "stop", "speak:answer")) { "${core.log}" }
        check(page == listOf(SharedSpeaker.PREEMPTED)) { "the page is told its read-aloud was replaced: $page" }
        // The read-aloud lane cannot stop the answer, and a new read-aloud is refused while it speaks.
        shared.page.stop(); check(core.log.last() == "speak:answer") { "page stop leaves the answer: ${core.log}" }
        check(shared.page.speak("again", null) { page += it } && page.last() == SharedSpeaker.PREEMPTED && core.log.none { it == "speak:again" }) { "refused while the answer speaks: ${core.log}" }
        core.pending!!(null); check(handsFree == listOf<String?>(null)) { "the answer's own done arrives: $handsFree" }
        // After the answer ended the page can speak again, and its stop works.
        check(shared.page.speak("later", null) { page += it } && core.log.last() == "speak:later")
        shared.page.stop(); check(core.log.last() == "stop")
        // The hands-free stop clears the flag even though no done follows a stop.
        shared.handsFree.speak("answer2", null) {}; shared.handsFree.stop()
        check(shared.page.speak("after stop", null) {} && core.log.last() == "speak:after stop")
    }
    println("SharedSpeakerChecks OK")
}
