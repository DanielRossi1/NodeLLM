package nodellm.gateway

import com.google.gson.JsonParser

/**
 * Runs one [VoiceTurn] on its own thread for the hands-free loop: pulls the turn's events in order and hands them to the
 * listener, then reports the end. An unexpected failure is attributed to the stage the turn had reached (`stt` until its `answering` event). A refused start (queue full, no speech model, denied) becomes a `failed` event naming stage
 * `stt`, so the page sees the same events as over HTTP. Nothing here queues work: the STT job is already in the node's queue
 * and the LLM job is started by the turn itself after STT succeeded.
 */
class VoiceTurnPump(private val start: (DecodedAudio, String?, String, String?) -> VoiceStart, private val finished: (VoiceTurn) -> Unit = {}) : TurnStarter {
    override fun start(utterance: DecodedAudio, language: String?, request: String, session: String?, listener: TurnListener): TurnHandle {
        val result = try { start(utterance, language, request, session) } catch (error: RuntimeException) {
            VoiceStart.Refused(Reply.error(500, "VOICE_TURN_FAILED", "The voice turn could not start."))
        }
        return when (result) {
            is VoiceStart.Refused -> {
                val error = runCatching { JsonParser.parseString(result.reply.body).asJsonObject }.getOrNull()
                val code = error?.get("code")?.asString ?: "VOICE_TURN_FAILED"
                val message = error?.get("message")?.asString ?: "The voice turn could not start."
                Thread({
                    listener.event(VoiceEvent("failed", mapOf("stage" to "stt", "code" to code, "message" to message)))
                    listener.ended()
                }, "nodellm-voice-turn").apply { isDaemon = true }.start()
                TurnHandle { }
            }
            is VoiceStart.Started -> {
                val turn = result.turn
                Thread({
                    var stage = "stt" // the stage the turn reached: the answer stage begins with its `answering` event
                    try {
                        while (!turn.ended) for (event in turn.pull(PULL_MILLIS)) {
                            if (event.name == "answering" || event.data["stage"] == "llm") stage = "llm"
                            listener.event(event)
                        }
                    } catch (_: RuntimeException) {
                        turn.cancel()
                        listener.event(VoiceEvent("failed", mapOf("stage" to stage, "code" to "VOICE_TURN_FAILED", "message" to "The voice turn failed.")))
                    } finally { finished(turn); listener.ended() }
                }, "nodellm-voice-turn").apply { isDaemon = true }.start()
                TurnHandle { turn.cancel() }
            }
        }
    }

    private companion object { const val PULL_MILLIS = 200L }
}
