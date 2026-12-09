package nodellm.gateway

/** Plan-without-action: an announced action that ends a tool-enabled answer gets one re-prompt per user turn, in English and Italian. */
fun main() {
    val search = listOf("web.search", "web.fetch")
    val english = "I will search for the latest release notes."
    val italian = "Cercherò le informazioni aggiornate."
    check(PlanAnnouncement.announces(english) && PlanAnnouncement.announces("Let me check the page.")) { "english announcements" }
    check(PlanAnnouncement.announces(italian) && PlanAnnouncement.announces("Ok. Ora controllo il file.")) { "italian announcements" }
    check(!PlanAnnouncement.announces("Il controllo qualità è finito: la risposta è 4.")) { "noun controllo read as an announcement" }
    check(!PlanAnnouncement.announces("The capital of France is Paris.")) { "plain answer announced" }
    // A plan mentioned in the middle of a finished answer is not an announcement of the next step.
    check(!PlanAnnouncement.announces("I will search later if you want. " + "The answer is Paris, the capital of France. ".repeat(8))) { "middle plan read as tail" }

    // One re-prompt, with the exact wording, and the tool the words name.
    val prompt = PlanAnnouncement.reprompt(english, search, callsBlocked = false, stopped = true, used = 0, roomForStep = true)
    check(prompt == "If a tool is needed, call web.search now. If not, give the final answer.") { "prompt: $prompt" }
    check(PlanAnnouncement.isReprompt(prompt!!)) { "prompt not recognised by the gate" }
    check(PlanAnnouncement.reprompt("Controllo la pagina.", search, false, true, 0, true)?.contains("web.fetch") == true) { "fetch target" }

    // No re-prompt: a plain answer, a second use in the same user turn, blocked calls, a cut answer, no room, or no tool offered.
    check(PlanAnnouncement.reprompt("The capital is Paris.", search, false, true, 0, true) == null) { "plain answer re-prompted" }
    check(PlanAnnouncement.reprompt(english, search, false, true, 1, true) == null) { "second re-prompt in one turn" }
    check(PlanAnnouncement.reprompt(english, search, true, true, 0, true) == null) { "blocked calls re-prompted" }
    check(PlanAnnouncement.reprompt(english, search, false, false, 0, true) == null) { "cut answer re-prompted" }
    check(PlanAnnouncement.reprompt(english, search, false, true, 0, false) == null) { "re-prompt without room" }
    check(PlanAnnouncement.reprompt(english, emptyList(), false, true, 0, true) == null) { "re-prompt without tools" }

    // Several tools and no matching words: every offered tool is named; a single offered tool is named alone.
    check(PlanAnnouncement.target("I will look at it.", listOf("project.read_file", "code.run")).contains("one of these tools")) { "several tools" }
    check(PlanAnnouncement.target(english, listOf("web.fetch")) == "web.fetch") { "single tool" }
    println("PlanAnnouncementChecks passed")
}
