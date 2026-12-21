package nodellm.gateway

/**
 * The phone's messaging app, reached by intent. [openDraft] opens it with [number] and [body] prefilled and returns; the person
 * presses Send there. Nothing is ever sent by NodeLLM, and no SMS permission is used. Throws [ServiceUnavailable] when the app
 * is not in front or no messaging app answers the request.
 */
interface SmsSource {
    fun openDraft(number: String, body: String)

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: SmsSource = object : SmsSource {
            override fun openDraft(number: String, body: String) = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/**
 * Lets a tool ask whether another service's switch is on now. The registry binds it to the owner's switches; until then every
 * switch reads as off, so a tool never uses a service the owner has not enabled.
 */
class ServiceSwitchView {
    @Volatile internal var switchedOn: () -> Set<BuiltinService> = { emptySet() }
    fun isOn(service: BuiltinService): Boolean = service in switchedOn()
}

/**
 * The sms_draft tool. It prepares a text message and opens the messaging app; the person presses Send. It changes no state by
 * itself, but it puts text in front of the person, so mcp.call asks the master for each call. The recipient is a phone number
 * (digits, a leading +, spaces and dashes; 3 to 20 digits) or, when the Contacts switch is on, a contact name. The message is at
 * most 1000 characters. Numbers are shown redacted in results, and the message text is never repeated back.
 */
internal object SmsBridge {
    const val MAX_BODY = 1_000
    const val MAX_RECIPIENT = 100
    const val MIN_DIGITS = 3
    const val MAX_DIGITS = 20
    private const val CONTACT_LOOKUP = 5
    private val NUMBER_CHARACTERS = Regex("[0-9+\\- ]+")
    private const val NOT_A_NUMBER_NO_CONTACTS =
        "is not a phone number, and Contacts is off, so names cannot be looked up. Give a phone number, or the owner can turn on Contacts in Administration > MCP > Built-in tools."

    fun tool(source: SmsSource, contacts: ContactsSource, switches: ServiceSwitchView) = BuiltinTool("sms_draft",
        "Opens the Messages app with a text message ready to send; the person presses Send. The master approves each call. Use to message someone. Not for sending silently or reading messages.",
        """{"type":"object","properties":{"to":{"type":"string","description":"Phone number such as +39 333 123 4567, or a contact name"},""" +
            """"body":{"type":"string","description":"Message text, up to $MAX_BODY characters"}},"required":["to","body"]}""",
        BuiltinService.SMS) { arguments ->
        val recipient = BuiltinToolSet.string(arguments, "to", MAX_RECIPIENT).trim()
        val body = BuiltinToolSet.string(arguments, "body", MAX_BODY)
        require(recipient.isNotEmpty()) { "to must not be blank" }
        require(body.isNotBlank()) { "body must not be blank" }
        val target = resolve(recipient, contacts, switches)
        source.openDraft(target.number, body)
        "Opened Messages with a draft to ${target.shown}; the person must press Send. NodeLLM did not send anything and cannot tell whether it is sent."
    }

    /** Where a draft goes: the [number] handed to the messaging app and the [shown] name or redacted number for the result. */
    internal data class Target(val number: String, val shown: String)

    internal fun resolve(recipient: String, contacts: ContactsSource, switches: ServiceSwitchView): Target {
        if (NUMBER_CHARACTERS.matches(recipient)) return Target(normalize(recipient), redact(recipient))
        if (!switches.isOn(BuiltinService.CONTACTS)) throw IllegalArgumentException("\"${recipient.take(40)}\" $NOT_A_NUMBER_NO_CONTACTS")
        val withNumber = contacts.search(recipient, CONTACT_LOOKUP).filter { contact -> contact.phones.any(::validNumber) }
        if (withNumber.isEmpty()) throw IllegalArgumentException("No contact matching \"${recipient.take(40)}\" has a phone number. Give a phone number instead.")
        if (withNumber.size > 1) throw IllegalArgumentException("More than one contact matches \"${recipient.take(40)}\": " +
            withNumber.joinToString(", ") { it.displayName.take(40) } + ". Use the full name or a phone number.")
        val contact = withNumber.single()
        return Target(normalize(contact.phones.first(::validNumber)), contact.displayName.take(40).ifBlank { "a contact" })
    }

    /** Digits, a leading +, spaces and dashes only, with 3 to 20 digits. */
    internal fun validNumber(text: String): Boolean {
        val trimmed = text.trim()
        if (!NUMBER_CHARACTERS.matches(trimmed) || trimmed.drop(1).contains('+')) return false
        return trimmed.count { it.isDigit() } in MIN_DIGITS..MAX_DIGITS
    }

    private fun normalize(text: String): String {
        val trimmed = text.trim()
        require(validNumber(trimmed)) { "to must be a phone number of $MIN_DIGITS to $MAX_DIGITS digits (digits, a leading +, spaces and dashes), or a contact name" }
        return trimmed.filter { it.isDigit() || it == '+' }
    }

    /** A number for results and logs: only the last two digits remain. */
    fun redact(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length <= 2) "***" else "***" + digits.takeLast(2)
    }
}
