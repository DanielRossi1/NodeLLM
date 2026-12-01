package nodellm.gateway

/** Master-only switches for the sandbox languages (reached through AdminRoutes, native channel only). */
internal object SandboxAdminRoutes {
    private const val PATH = "/api/admin/sandbox-languages"
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (path != PATH && !path.startsWith("$PATH/")) return null
        val id = path.removePrefix(PATH).trim('/')
        return try {
            when {
                id.isEmpty() && method == "GET" -> Reply.json(200, mapOf("languages" to SandboxLanguages.describe()))
                id.isNotEmpty() && method == "PUT" -> {
                    val data = JsonInput.objectFrom(body)
                    require(data.keySet() == setOf("enabled") && data.get("enabled").let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }) { "Send only enabled as true or false." }
                    SandboxLanguages.setEnabled(id.take(32), data.get("enabled").asBoolean)
                    Reply.json(200, mapOf("languages" to SandboxLanguages.describe()))
                }
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
            }
        } catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_SANDBOX_LANGUAGE", error.message ?: "Invalid language setting.") }
    }
}
