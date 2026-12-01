package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

/** Regression: folding changes UTF-16 offsets, which must not be used to slice the original chat text. */
fun main() {
    val random = java.util.Random(39)
    val alphabet = listOf("a", "Z", " ", "è", "é", "ﬁ", "㎏", "한", "글", "ΟΔΟΣ ", "क़ि", "🙂", "İ", "ß", "①")
    var checks = 0
    repeat(2_000) {
        val text = buildString { repeat(random.nextInt(40)) { append(alphabet[random.nextInt(alphabet.size)]) } }
        val folded = ChatSearchTool.fold(text)
        for (position in folded.indices) {
            val index = ChatSearchTool.originalIndex(text, position)
            val next = index + Character.charCount(text.codePointAt(index))
            check(ChatSearchTool.fold(text.substring(0, index)).length <= position &&
                position < ChatSearchTool.fold(text.substring(0, next)).length) { "$text @$position" }
            checks++
        }
        check(ChatSearchTool.originalIndex(text, folded.length) == text.length)
    }
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry(); val key = keys.issue(master, Channel.NATIVE, "user", Scopes.user)
    val user = keys.authenticate(key.secret)!!
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit) =
            GenerationOutcome(FinishReason.STOP, 1, 1)
        override fun close() = Unit
    }, keys::active)
    val workspace = UserWorkspace()
    val gateway = Gateway(keys, jobs, workspace = workspace, limiter = RequestRateLimiter.unlimited())
    try {
        for (prefix in listOf("안녕하세요 ".repeat(60), "ﬁne ".repeat(200), "5㎏ ".repeat(150),
            "perché è così ".repeat(40), "पानी ".repeat(80), "ΟΔΟΣ ".repeat(90))) {
            val text = prefix + "il Contratto firmato"
            val body = """{"title":"T","messages":[{"type":"user","text":${Gson().toJson(text)},"complete":true}]}"""
            val chat = JsonParser.parseString(gateway.dispatch("POST", "/api/chats", "Bearer ${key.secret}",
                "application/json", body.toByteArray()).body).asJsonObject["id"].asString
            val output = ChatSearchTool(workspace).execute(user,
                mapOf("query" to "contratto", "chat" to chat)) { false }.output
            check("Contratto firmato" in output) { "match after ${prefix.take(12)}: $output" }
            checks++
        }
    } finally { jobs.close() }
    println("Chat search excerpt checks passed: $checks checks, Unicode fold offsets map to original text")
}
