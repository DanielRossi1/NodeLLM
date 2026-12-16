package nodellm.core

import java.time.ZonedDateTime

/** Regression (23 November, phone): a greeting spent reasoning tokens at medium. Short greetings get a smaller ceiling and a direct-reply hint; short but hard turns stay standard. */
fun main() {
    for (greeting in listOf("Ciao", "grazie!", "grazie mille!", "ok", "buongiorno", "Hello", "thanks", "  Ciao  ")) check(TurnComplexity.of(greeting) == TurnWeight.SHORT) { "$greeting is short" }
    for (hard in listOf("Dimostra che √2 è irrazionale", "integrale di x^2 sin x", "x = 3", "f(x) = {1}")) check(TurnComplexity.of(hard) == TurnWeight.STANDARD) { "$hard is hard despite being short" }
    check(TurnComplexity.of("Ciao") == TurnWeight.SHORT) { "offered tools do not change the class of a greeting" }
    check(TurnComplexity.of("Ciao\nTutto bene") == TurnWeight.STANDARD) { "multi-line text is standard" }
    // SHORT is a closed lexicon, not "any text of at most 4 words": words outside it make a turn STANDARD at any length.
    check(TurnComplexity.of("a".repeat(24)) == TurnWeight.STANDARD) { "a word outside the lexicon is standard" }
    check(TurnComplexity.of("grazie mille!") == TurnWeight.SHORT && TurnComplexity.of("hola") == TurnWeight.SHORT) { "greeting and thanks in other languages are SHORT" }
    check(TurnComplexity.of("Tschüss") == TurnWeight.SHORT && TurnComplexity.of("obrigado") == TurnWeight.SHORT) { "accents are folded" }
    check(TurnComplexity.of("ok grazie") == TurnWeight.SHORT && TurnComplexity.of("va bene") == TurnWeight.SHORT) { "short acknowledgement combinations are SHORT" }
    for (work in listOf("Rifai la rinomina.", "procedi", "fallo", "continua", "do it", "go on", "rename it", "Spiegami la fotosintesi")) {
        check(TurnComplexity.of(work) == TurnWeight.STANDARD) { "$work is work, not small talk" }
    }
    check(TurnComplexity.of("Ciao?") == TurnWeight.STANDARD) { "a question mark makes a turn STANDARD" }
    check(TurnComplexity.of("Ciao 🙂") == TurnWeight.SHORT) { "emoji are tolerated, not words" }
    // Acknowledgements after a reply that asks or offers an action are a go-ahead: STANDARD, so tools may run.
    val asked = listOf(ChatMessage("user", "Pulisci la cartella"), ChatMessage("assistant", "Vuoi che elimini il file vecchio?"))
    for (yes in listOf("sì", "ok", "va bene", "yes", "ok grazie")) {
        check(TurnComplexity.weigh(asked + ChatMessage("user", yes), GenerationParameters()) == TurnWeight.STANDARD) { "$yes after a question is a go-ahead" }
    }
    check(TurnComplexity.weigh(asked + ChatMessage("user", "grazie"), GenerationParameters()) == TurnWeight.SHORT) { "thanks after a question stay SHORT" }
    val plain = listOf(ChatMessage("user", "Spiega"), ChatMessage("assistant", "Ecco la risposta completa."))
    check(TurnComplexity.weigh(plain + ChatMessage("user", "ok"), GenerationParameters()) == TurnWeight.SHORT) { "ok after a plain answer is SHORT" }
    val answered = asked + ChatMessage("user", "sì") + ChatMessage("assistant", "Fatto.") + ChatMessage("user", "ok")
    check(TurnComplexity.weigh(answered, GenerationParameters()) == TurnWeight.SHORT) { "only the reply before the latest turn counts" }
    check(TurnComplexity.weigh(asked, GenerationParameters(latestUserReply = "sì")) == TurnWeight.STANDARD) { "a client reply after a question is a go-ahead" }
    check(TurnComplexity.proposes("Vuoi che elimini il file? 🙂") && TurnComplexity.proposes("Ecco.\nPosso procedere con la modifica.")) { "proposals are detected" }
    check(!TurnComplexity.proposes("Fatto.") && !TurnComplexity.proposes(null)) { "plain replies are not proposals" }
    check(TurnComplexity.callsBlocked(listOf(ChatMessage("user", "hola")), GenerationParameters(tools = listOf(ModelTool("code.execute", "d", "code", "p"))))) { "a SHORT turn with tools blocks calls" }
    check(!TurnComplexity.callsBlocked(listOf(ChatMessage("user", "Rifai la rinomina.")), GenerationParameters(tools = listOf(ModelTool("code.execute", "d", "code", "p"))))) { "work keeps tool calls" }
    // Table (24 November, phone): only small talk is SHORT; any request, question, digit or length makes a turn STANDARD.
    val standardCases = listOf("Spiegami in due frasi cos e la fotosintesi", "Quanto fa 17 volte 23", "Come stai?", "cos e la fotosintesi",
        "Che ore sono?", "Ciao a tutti amici miei", "Ciao, puoi aiutarmi con il codice?", "explain photosynthesis", "what time is it", "Ciao 2")
    for (text in standardCases) check(TurnComplexity.of(text) == TurnWeight.STANDARD) { "$text is a request, not small talk" }
    check(TurnComplexity.of("ciao") == TurnWeight.SHORT && TurnComplexity.of("Ciao!") == TurnWeight.SHORT) { "greeting with punctuation" }
    check(TurnComplexity.of("Ciao a tutti") == TurnWeight.SHORT) { "four words short" }
    // Whole words only (the former RequestLexicon contract): a lexicon word inside a longer word never makes a turn SHORT.
    for (embedded in listOf("Ciaone", "sciaogni", "ciaociao1", "siamo", "nopeness", "bienvenue")) check(TurnComplexity.of(embedded) == TurnWeight.STANDARD) { "$embedded is not the lexicon word" }
    check(ShortTurnLexicon.covers("ciao") && !ShortTurnLexicon.covers("sciao") && !ShortTurnLexicon.covers("ciaone")) { "covers matches whole tokens" }
    check(TurnComplexity.of("uno due tre quattro cinque") == TurnWeight.STANDARD) { "five words are standard" }
    check(ReasoningBudget.tokens("low", 4096, TurnWeight.SHORT) == 192 && ReasoningBudget.tokens("medium", 4096, TurnWeight.SHORT) == 341) { "short ceilings" }
    check(ReasoningBudget.tokens("high", 4096, TurnWeight.SHORT) == 512) { "high short ceiling" }
    check(ReasoningBudget.tokens("low", 16384) == 512 && ReasoningBudget.tokens("medium", 16384, TurnWeight.STANDARD) == 1024) { "standard unchanged" }
    check(ReasoningBudget.tokens("medium", 16384, TurnWeight.SHORT) == 341) { "short turns never exceed the effort cap" }
    check(ReasoningBudget.tokens("high", 512, TurnWeight.SHORT) == 256) { "answer room still applies to short turns" }
    check(ReasoningBudget.tokens("low", 100, TurnWeight.SHORT) == 50) { "answer half is kept on tiny outputs" }
    check(ReasoningBudget.tokens("low", 1, TurnWeight.SHORT) == 1) { "always at least one token" }
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "x".repeat(200))), GenerationParameters()) == TurnWeight.STANDARD) { "history supplies the latest turn" }
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "x".repeat(200))), GenerationParameters(latestUserReply = "Ciao")) == TurnWeight.SHORT) { "client reply is the latest turn" }
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "Ciao")), GenerationParameters(tools = listOf(ModelTool("code.execute", "d", "code", "p")))) == TurnWeight.SHORT) { "a work tool keeps a greeting SHORT" }
    val skills = ModelTool("skills.read", "d", "name", "p")
    val question = ModelTool("user.ask", "d", "question", "p")
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "Ciao")), GenerationParameters(tools = listOf(skills, question))) == TurnWeight.SHORT) { "always-offered tools keep a greeting SHORT" }
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "Ciao")), GenerationParameters(tools = listOf(skills, question, ModelTool("web.search", "d", "query", "p")))) == TurnWeight.SHORT) { "a work tool keeps a greeting SHORT" }
    val saver = ModelTool("skills.create", "d", "name", "p")
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "Ciao")), GenerationParameters(tools = listOf(skills, question, saver))) == TurnWeight.SHORT) { "the default skill saver is not work" }
    check(TurnComplexity.weigh(listOf(ChatMessage("user", "Ciao")), GenerationParameters(tools = listOf(skills, saver, ModelTool("code.execute", "d", "code", "p")))) == TurnWeight.SHORT) { "a work tool beside the saver keeps a greeting SHORT" }

    // Regression (25 November, phone): "ok" with work tools offered was never SHORT, so the call block never applied and
    // the model opened Create skill and Read guide. The class follows the text; the block follows the class and the tools.
    val workTools = listOf(skills, ModelTool("data.csv", "d", "path", "p"), ModelTool("chat.search", "d", "query", "p"))
    val workParameters = GenerationParameters(thinkingEffort = "medium", tools = workTools)
    val okTurn = listOf(ChatMessage("user", "ok"))
    check(TurnComplexity.weigh(okTurn, workParameters) == TurnWeight.SHORT) { "ok is SHORT with work tools offered" }
    check(TurnComplexity.blocksToolCalls(TurnComplexity.weigh(okTurn, workParameters), toolsOffered = true)) { "ok bans tool calls" }
    check(!TurnComplexity.thinkingFor(okTurn, workParameters)) { "ok does not reason at medium" }
    for (confirmation in listOf("va bene", "sì", "ok grazie")) check(TurnComplexity.weigh(listOf(ChatMessage("user", confirmation)), workParameters) == TurnWeight.SHORT) { "$confirmation is a SHORT confirmation in Work" }
    val explain = listOf(ChatMessage("user", "Spiegami la fotosintesi"))
    check(TurnComplexity.weigh(explain, workParameters) == TurnWeight.STANDARD && !TurnComplexity.blocksToolCalls(TurnWeight.STANDARD, toolsOffered = true)) { "an explanation stays STANDARD and keeps tools" }

    val now = ZonedDateTime.parse("2026-11-23T10:00:00+01:00[Europe/Rome]")
    // SHORT turns carry no tail (24 November, phone): English text after "Ciao" was imitated. Time questions keep the node clock.
    check(TurnTail.shortTail(now, "Ciao") == null && TurnTail.shortTail(now, "grazie!") == null) { "short turns carry no tail" }
    check(TurnTail.shortTail(now, "Che ore sono?") == NowContext.turnNote(now)) { "a time question keeps the node clock" }
    check(TurnTail.render(now, "medium", "", codeTools = false) == DeliberationGuidance.depth("medium") + "\n\n" + NowContext.turnNote(now)) { "standard tail is unchanged" }
    check(TurnComplexity.of("Disegna un grafico delle vendite") == TurnWeight.STANDARD) { "a drawing request keeps its hint, so it is standard" }
    // Thinking switch (23 November): SHORT turns answer directly unless effort is explicitly high; low never reasons.
    for (effort in listOf("medium", "auto")) check(!TurnComplexity.thinkingEnabled(effort, TurnWeight.SHORT)) { "$effort SHORT is off" }
    check(TurnComplexity.thinkingEnabled("high", TurnWeight.SHORT)) { "explicit high keeps reasoning for SHORT" }
    for (effort in listOf("low", "medium", "auto", "high")) {
        check(TurnComplexity.thinkingEnabled(effort, TurnWeight.STANDARD) == (effort != "low")) { "$effort STANDARD follows the effort" }
    }
    check(!TurnComplexity.thinkingEnabled("low", TurnWeight.SHORT) && !TurnComplexity.thinkingEnabled("low", TurnWeight.STANDARD)) { "low never reasons" }
    // Regression (24 November, phone): the /v1 reasoning prefix followed the model capability only, so a SHORT answer got a "<think>" it never opened.
    val longQuestion = listOf(ChatMessage("user", "Spiegami in due frasi cos e la fotosintesi"))
    check(TurnComplexity.thinkingFor(longQuestion, GenerationParameters(thinkingEffort = "medium"))) { "a request is STANDARD: reasons at medium" }
    check(!TurnComplexity.thinkingFor(longQuestion, GenerationParameters(thinkingEffort = "low"))) { "low never reasons" }
    check(TurnComplexity.thinkingFor(listOf(ChatMessage("user", "Quanto fa 17 volte 23")), GenerationParameters(thinkingEffort = "medium"))) { "arithmetic is STANDARD: reasons" }
    check(!TurnComplexity.thinkingFor(listOf(ChatMessage("user", "Ciao")), GenerationParameters(thinkingEffort = "medium"))) { "greeting at medium does not reason" }
    check(TurnComplexity.thinkingFor(listOf(ChatMessage("user", "Ciao")), GenerationParameters(thinkingEffort = "high"))) { "explicit high reasons for a greeting" }
    check(TurnComplexity.weigh(emptyList(), GenerationParameters()) == TurnWeight.STANDARD) { "no turn text is standard, not an empty short turn" }
    check(TurnComplexity.weigh(listOf(ChatMessage("assistant", "Ciao")), GenerationParameters()) == TurnWeight.STANDARD) { "no user turn is standard" }

    println("Turn complexity checks passed: short greetings get smaller reasoning ceilings and a direct-reply hint; short hard turns and standard turns are unchanged")
}
