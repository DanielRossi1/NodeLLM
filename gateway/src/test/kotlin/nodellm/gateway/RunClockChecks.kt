package nodellm.gateway

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.android.NativePrompt
import nodellm.core.*

/**
 * Regression: the Work tail carried the live minute, so steps 2..N of one run rendered a different latest user
 * turn than step 1 and lost prefix reuse. The run's clock is captured once and every step renders with it.
 */
fun main() {
    val zone = ZoneId.of("Europe/Rome")
    val start = ZonedDateTime.of(2026, 11, 25, 10, 14, 0, 0, zone)
    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val user = ChatMessage("user", "Crea un file di prova")
    val code = ModelTool("code.run", "Run code.", "code", "Code.")
    val parameters = GenerationParameters(tools = listOf(code))
    // The run clock is captured when the run is created; the first step must see the same time as the run start.
    val run = ConversationRun(identity, GenerationRequest(listOf(user), null, parameters), listOf(code), maximumSteps = 8, timeoutMillis = 60_000)

    // Step 1 and step 2 of the same run, a minute apart in real time: both use the run's clock, so the tail is identical.
    val stepOne = ConversationParameters.prepare(run, 512)
    val step1 = NativePrompt("SYSTEM", stepOne.copy(nodeClock = start), turnMessages = listOf(user)).encode(listOf(user)).second
    val toolStep = listOf(user, ChatMessage("assistant", "<tool_call>code.run</tool_call>"), ChatMessage("tool", "2", toolCallId = "c1", name = "code.run"))
    val step2 = NativePrompt("SYSTEM", stepOne.copy(nodeClock = start), turnMessages = toolStep).encode(toolStep).second
    check(step1.last().toList() == step2[1].toList()) { "the latest user turn carries the same tail on every step of a run" }
    check(step1.first().toList() == step2.first().toList()) { "the system prompt is identical across steps" }
    check(String(step2[1], Charsets.UTF_8).endsWith("The node's local time is 10:14 (Europe/Rome). ${TurnTail.LANGUAGE}")) { "the time shown is the run's start, not the render time" }

    // The clock travels from the run into every prepared step, so a later step cannot pick up the render minute.
    check(ConversationParameters.prepare(run, 512).nodeClock == run.nodeClock) { "prepared steps carry the run clock" }
    check(ConversationParameters.prepare(run, 1024).nodeClock == run.nodeClock) { "every step size carries the same run clock" }

    // Without a run clock (chat completions, warm-up) the render time is used, as before.
    val later = start.plusMinutes(2)
    check(String(NativePrompt("SYSTEM", GenerationParameters(tools = listOf(code)), now = later, turnMessages = listOf(user)).encode(listOf(user)).second.last(), Charsets.UTF_8).contains("10:16")) { "no run clock: the render time" }
    println("Run clock checks passed: steps of one run render the same date and time tail; prepared steps carry the run clock")
}
