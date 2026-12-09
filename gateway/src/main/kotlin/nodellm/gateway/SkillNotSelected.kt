package nodellm.gateway

/** A guide the user exists and may use, but did not select for this chat. The model gets the reason, not the text. */
internal class SkillNotSelected(name: String) :
    RuntimeException("Skill ${name.take(64)} is not selected for this chat. Ask the user to select it in the Skills menu."), ClientSafeFailure {
    override val clientMessage: String get() = message.orEmpty()
}
