package nodellm.gateway

/** One contact: its display name and up to three phone numbers and three email addresses. */
data class Contact(val displayName: String, val phones: List<String>, val emails: List<String>)

/** Contacts whose name matches [query], at most [maximum], in the provider's order. */
interface ContactsSource {
    fun search(query: String, maximum: Int): List<Contact>
}

/** The contacts_search tool: read-only, up to 10 contacts for a query of 1 to 100 characters. */
internal object ContactsBridge {
    const val MAX_CONTACTS = 10
    const val MAX_QUERY = 100
    private const val MAX_VALUES = 3
    private const val TEXT_CHARACTERS = 100

    fun tool(source: ContactsSource) = BuiltinTool("contacts_search",
        "Finds phone contacts by name; up to 10 results with phone numbers and email addresses. Use to look up a person's number or email. Not for adding or editing contacts.",
        """{"type":"object","properties":{"query":{"type":"string","description":"Name or part of a name, up to 100 characters"}},"required":["query"]}""",
        BuiltinService.CONTACTS) { arguments ->
        val query = BuiltinToolSet.string(arguments, "query", MAX_QUERY)
        require(query.isNotBlank()) { "query must not be blank" }
        text(query, source.search(query, MAX_CONTACTS))
    }

    internal fun text(query: String, contacts: List<Contact>): String {
        if (contacts.isEmpty()) return "No contact matches \"${query.take(MAX_QUERY)}\"."
        val lines = contacts.take(MAX_CONTACTS).map { contact ->
            val phones = contact.phones.take(MAX_VALUES).joinToString(", ").ifEmpty { "none" }
            val emails = contact.emails.take(MAX_VALUES).joinToString(", ").ifEmpty { "none" }
            "- ${contact.displayName.take(TEXT_CHARACTERS).ifBlank { "(no name)" }} | phone: ${phones.take(TEXT_CHARACTERS)} | email: ${emails.take(TEXT_CHARACTERS)}"
        }
        return "Contacts matching \"${query.take(MAX_QUERY)}\" (${lines.size}, at most $MAX_CONTACTS):\n" + lines.joinToString("\n")
    }
}
