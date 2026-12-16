package nodellm.gateway

import nodellm.core.*

/** skills.create is offered only when the turn asks to save a skill (IT and EN) or the master allows it; skills.read is unchanged. */
fun main() {
    fun asks(text: String) = SkillSaveRequest.asked(listOf(ChatMessage("user", text)), GenerationParameters())
    listOf("Crea una skill per le ricette", "crea skill di traduzione", "Ricorda questa procedura per i backup", "salva come guida il piano",
        "Salvami questa procedura", "Create a skill that greets", "please save this as a guide", "Remember this procedure: reset the router")
        .forEach { check(asks(it)) { "explicit save request not detected: $it" } }
    listOf("Ciao", "ok", "grazie, perfetto", "Spiegami cos'è una skill", "Come funziona la guida del telefono?", "What is a skill?",
        "Quanto costa la procedura?", "Scrivi una poesia")
        .forEach { check(!asks(it)) { "turn without a save request detected as one: $it" } }
    check(SkillSaveRequest.asked(listOf(ChatMessage("user", "Ciao"), ChatMessage("assistant", "Ciao"), ChatMessage("user", "crea una skill")), GenerationParameters()))
    check(!SkillSaveRequest.asked(listOf(ChatMessage("user", "crea una skill"), ChatMessage("user", "ok")), GenerationParameters())) { "only the latest user turn counts" }
    check(SkillSaveRequest.asked(listOf(ChatMessage("user", "ok")), GenerationParameters(latestUserReply = "salva come skill"))) { "the client reply is the latest turn" }

    val all = setOf(BuiltinSkills.NAME, UserQuestion.NAME, ModelSkills.CREATE)
    check(DefaultChatTools.names(all) == listOf(BuiltinSkills.NAME, UserQuestion.NAME)) { "default chat omits skills.create" }
    check(ConversationRoutes.automatic(listOf(BuiltinSkills.NAME, UserQuestion.NAME), false, false, saveSkill = false) == listOf(MathTool.NAME)) { "no save request, no skills.create (the calculator is a default)" }
    check(ConversationRoutes.automatic(listOf(BuiltinSkills.NAME), false, false, saveSkill = true) == listOf(ModelSkills.CREATE, MathTool.NAME)) { "save request adds it next to skills.read" }
    check(ConversationRoutes.automatic(listOf(UserQuestion.NAME), false, false, saveSkill = true) == listOf(MathTool.NAME)) { "skills.create needs the skill reader" }
    println("Skill save request checks passed: skills.create follows an explicit IT/EN request or the master's ALLOW, not every chat")
}
