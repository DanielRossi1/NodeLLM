package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * Regression: the warm-up replays the master's saved signature, so its system prefix must be byte-identical to the
 * system prefix of the real turn that produced the signature. A mismatch would make every warm-up a cache miss.
 */
fun main() {
    val now = ZonedDateTime.of(2026, 11, 23, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val tool = ModelTool("web.fetch", "Read a page", "url", "Public HTTPS URL", listOf("offset" to "Offset"), setOf("offset"))
    val real = GenerationParameters(maximumTokens = 512, thinkingEffort = "high", personalInstructions = "Be brief.",
        skillContext = "Skill A: greet", tools = listOf(tool), cacheOwner = "owner-1", clientInstructions = "Client note")
    val turn = NativePrompt("SYSTEM", real, now = now).encode(listOf(ChatMessage("user", "Ciao")))
    val signature = PrefixSignature.of(real, promptTokens = 1331, rate = PrefixRate(1024, 26_000))
    val saved = PrefixSignature.decode(signature.encode())
    val warm = saved.warmUpParameters()
    val warmUp = NativePrompt("SYSTEM", warm, now = now).encode(listOf(ChatMessage("user", "Warm-up.")))

    check(warmUp.second[0].toList() == turn.second[0].toList()) { "warm-up system prefix must equal the real turn's system prefix" }
    check(warmUp.first[0].toList() == turn.first[0].toList()) { "the system role matches" }
    check(NativePrompt("SYSTEM", warm, now = now).tools.toList() == NativePrompt("SYSTEM", real, now = now).tools.toList()) { "tool schema matches" }
    check(PrefixSignature.of(warm, 1331, PrefixRate(1024, 26_000)) == signature) { "replaying the warm-up gives back the saved signature" }
    check(warm.prefillOnly && warm.maximumTokens == 1 && warm.cacheOwner == "owner-1") { "warm-up is prefill-only under the owner's key" }
    check(warm.clientInstructions.isEmpty()) { "per-request client text is never part of the warm-up" }

    val otherTools = NativePrompt("SYSTEM", real.copy(tools = emptyList()), now = now).encode(listOf(ChatMessage("user", "Ciao")))
    // Tools reach the template as their own schema, not as system bytes: the schema is what must differ.
    check(NativePrompt("SYSTEM", real.copy(tools = emptyList()), now = now).tools.toList() != NativePrompt("SYSTEM", real, now = now).tools.toList()) { "a different tool set is a different prefix (no false match)" }
    check(otherTools.second[0].toList() != turn.second[0].toList()) { "the system bytes name the offered tools, so another tool set is another prefix" }
    val nextDay = NativePrompt("SYSTEM", warm, now = now.plusDays(1)).encode(listOf(ChatMessage("user", "Warm-up.")))
    check(nextDay.second[0].toList() != warmUp.second[0].toList()) { "the date is part of the prefix, so a new day is a miss by design" }
    println("Prefix warm-up checks passed: warm-up system prefix equals the real turn's prefix")
}
