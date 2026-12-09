package nodellm.android

import nodellm.core.ChatMessage
import nodellm.core.GenerationParameters
import java.security.MessageDigest

/** Greedy text-only answers and their SHA-256: the same prompts before and after the image path exists must hash alike. */
object VisionTextHash {
    private val prompts = listOf("Say hello in one short sentence.", "Name the three primary colors of light.", "What is 17 times 3? Reply with the number only.")

    fun run(backend: NativeBackend, label: String): Map<String, Any?> {
        val answers = prompts.map { prompt ->
            val out = StringBuilder()
            backend.generate("vision", listOf(ChatMessage("user", prompt)),
                GenerationParameters(40, 0.0, 1.0, nodeClock = FixedClock.NOW), { false }) { out.append(it) }
            out.toString()
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(answers.joinToString("\u0001").toByteArray())
        return mapOf("label" to label, "answers" to answers, "sha256" to digest.joinToString("") { "%02x".format(it) })
    }
}
