package nodellm.gateway
private val PAGE_VALUE = Regex("[0-9]{1,3}")

private val ID_VALUE = Regex("[0-9]{1,6}")

private val PAGE_DIGITS = Regex("\\d{1,3}")

private val ID_DIGITS = Regex("\\d{1,6}")

/** Spellings small models use for browser arguments, mapped to the canonical ones before validation; validation itself stays strict. */
internal object BrowserArguments {
    private val aliases = mapOf(
        "url" to setOf("link", "address", "href", "uri", "website", "site", "page_url"),
        "id" to setOf("ref", "element", "index", "number", "element_id", "target"),
        "text" to setOf("query", "search", "term", "q", "value", "input", "content"),
        "submit" to setOf("enter", "press_enter", "send"),
        "page" to setOf("chunk", "page_number", "pagenumber", "n"))
    private val allowed = mapOf("browser.open" to setOf("url"), "browser.read" to setOf("page"), "browser.find" to setOf("text"),
        "browser.click" to setOf("id"), "browser.type" to setOf("id", "text", "submit"), "browser.back" to setOf("note"), "browser.close" to setOf("note"))
    private val required = mapOf("browser.open" to setOf("url"), "browser.find" to setOf("text"), "browser.click" to setOf("id"), "browser.type" to setOf("id", "text"))

    fun isBrowser(tool: String) = tool in allowed

    fun normalize(tool: String, arguments: Map<String, String>): Map<String, String> {
        val keep = allowed[tool] ?: return arguments
        val result = LinkedHashMap(arguments)
        for (key in keep) if (key !in result) aliases[key]?.firstOrNull { it in result }?.let { result[key] = result.remove(it)!! }
        result["id"]?.let { value -> ID_DIGITS.find(value)?.let { result["id"] = it.value } }
        result["page"]?.let { value -> PAGE_DIGITS.find(value)?.let { result["page"] = it.value } }
        result["submit"]?.let { result["submit"] = (it.trim().lowercase() in setOf("true", "yes", "1", "enter", "y")).toString() }
        result["url"]?.let { result["url"] = withScheme(it.trim()) }
        return result
    }

    private fun withScheme(url: String) = when {
        url.startsWith("http://", true) -> "https://" + url.substring(7)
        url.contains("://") || url.isEmpty() -> url
        else -> "https://$url"
    }

    fun validate(tool: String, arguments: Map<String, String>) {
        val keep = allowed.getValue(tool)
        require(arguments.keys.all { it in keep }) { "Unknown argument. Use only: ${keep.joinToString(", ")}." }
        require(arguments.keys.containsAll(required[tool].orEmpty())) { "Missing argument. Required: ${required.getValue(tool).joinToString(", ")}." }
        arguments["id"]?.let { require(it.matches(ID_VALUE) && it.toInt() > 0) { "id must be an element number such as 12, taken from the page text." } }
        arguments["page"]?.let { require(it.matches(PAGE_VALUE) && it.toInt() > 0) { "page must be a positive number." } }
        arguments["submit"]?.let { require(it == "true" || it == "false") { "submit must be true or false." } }
        arguments["text"]?.let { require(it.length <= (if (tool == "browser.type") 500 else 200) && (tool == "browser.type" || it.isNotBlank())) { "text is empty or too long." } }
        arguments["url"]?.let { BrowserEgress.check(it) }
    }
}
