package nodellm.gateway

/** Public API 400s name the field and the expected form; no parser leaks Kotlin or Java internals. */
fun main() {
    val chat: (ByteArray) -> Any = { CompletionRequest.parse(it) }
    val messages: (ByteArray) -> Any = { MessagesRequest.parse(it) }
    val responses: (ByteArray) -> Any = { ResponsesRequest.parse(it) }
    val jobs: (ByteArray) -> Any = { GenerationRequest.parse(it) }
    val turn = "\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]"
    val cases = listOf(
        Triple(chat, "[]", "The body must be a JSON object"),
        Triple(chat, "{\"model\":\"m\",}", "one strict JSON document"),
        Triple(chat, "{$turn}", "\"model\" is required."),
        Triple(chat, "{\"model\":\"m\",$turn,\"foo\":1}", "Unsupported field \"foo\"."),
        Triple(chat, "{\"model\":\"m\",$turn,\"stream\":\"yes\"}", "\"stream\" must be true or false."),
        Triple(chat, "{\"model\":\"m\",$turn,\"temperature\":\"hot\"}", "\"temperature\" must be a number."),
        Triple(chat, "{\"model\":\"m\",$turn,\"temperature\":3}", "Sampling values are out of range: temperature 0 to 2, top_p above 0 up to 1"),
        Triple(chat, "{\"model\":\"m\",$turn,\"top_k\":-1}", "\"top_k\" must be between 0 and 10000."),
        Triple(chat, "{\"model\":\"m\",$turn,\"max_completion_tokens\":0}", "\"max_completion_tokens\" must be between 1 and"),
        Triple(chat, "{\"model\":\"m\",$turn,\"top_p\":\"x\"}", "\"top_p\" must be a number."),
        Triple(chat, "{\"model\":\"m\",$turn,\"presence_penalty\":5}", "presence_penalty and frequency_penalty -2 to 2"),
        Triple(chat, "{\"model\":\"m\",$turn,\"n\":2}", "\"n\" must be 1"),
        Triple(chat, "{\"model\":\"m\",$turn,\"user\":5}", "\"user\" must be a string of at most 256 characters."),
        Triple(chat, "{\"model\":\"m\",$turn,\"stop\":[\"\"]}", "\"stop\" must not be empty."),
        Triple(chat, "{\"model\":\"m\",$turn,\"stream_options\":{\"include_usage\":true}}", "is allowed only with \"stream\": true"),
        Triple(chat, "{\"model\":\"m\",\"messages\":\"hi\"}", "\"messages\" must be an array."),
        Triple(chat, "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"a\"},{\"role\":\"system\",\"content\":\"b\"}]}", "Message roles must be user or assistant"),
        Triple(chat, "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"a\"},{\"role\":\"assistant\",\"content\":\"b\"}]}", "The last message must have role \"user\"."),
        Triple(chat, "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\",\"image_url\":{}}]}]}", "Message content parts must be"),
        Triple(messages, "{\"model\":\"m\",$turn}", "\"max_tokens\" is required"),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":0,$turn}", "\"max_tokens\" must be between 1 and"),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":8,\"top_k\":-1,$turn}", "\"top_k\" must be between 0 and 10000."),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":8,\"top_p\":\"x\",$turn}", "\"top_p\" must be a number."),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":\"8\",$turn}", "\"max_tokens\" must be a number."),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":8,\"messages\":[{\"role\":\"system\",\"content\":\"x\"}]}", "put instructions in \"system\""),
        Triple(messages, "{\"model\":\"m\",\"max_tokens\":8,\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image\",\"source\":{}}]}]}", "images, documents and tool blocks are not supported"),
        Triple(responses, "{\"model\":\"m\"}", "\"input\" is required"),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"max_output_tokens\":0}", "\"max_output_tokens\" must be between 1 and"),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"top_p\":\"x\"}", "\"top_p\" must be a number."),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"top_k\":-1}", "Unsupported field \"top_k\"."),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"temperature\":3}", "top_p above 0 up to 1"),
        Triple(responses, "{\"model\":\"m\",\"input\":[{\"type\":\"function_call\"}]}", "function calls, files and images are not supported"),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"store\":\"no\"}", "\"store\" must be true or false."),
        Triple(responses, "{\"model\":\"m\",\"input\":\"hi\",\"previous_response_id\":\"x\"}", "Unsupported field \"previous_response_id\"."),
        Triple(jobs, "{\"model\":\"m\"}", "Send either \"messages\""),
        Triple(jobs, "{\"prompt\":\"\"}", "\"prompt\" must not be empty."),
        Triple(jobs, "{\"messages\":[{\"role\":\"user\",\"content\":\"a\",\"attachments\":[\"not-a-uuid\"]}]}", "must contain attachment ids (UUID strings)"),
        Triple(jobs, "{\"prompt\":\"hi\",\"parameters\":{\"maximumTokens\":\"x\"}}", "\"maximumTokens\" must be a number."),
        Triple(jobs, "{\"prompt\":\"hi\",\"parameters\":{\"topK\":-1}}", "\"topK\" must be between 0 and 10000."),
        Triple(jobs, "{\"prompt\":\"hi\",\"parameters\":{\"temperature\":3}}", "topP above 0 up to 1"),
    )
    for ((parse, body, expected) in cases) {
        val error = runCatching { parse(body.toByteArray()) }.exceptionOrNull()
            ?: throw IllegalStateException("Accepted an invalid body: $body")
        check(error is InvalidField) { "Not an actionable field error for $body: ${error.javaClass.name}: ${error.message}" }
        val message = error.message.orEmpty()
        check(expected in message) { "Expected \"$expected\" in \"$message\" for $body" }
        check(listOf("Failed requirement", "kotlin.", "java.", "Exception", "gson").none { it in message }) { "Internal detail leaked: $message" }
    }
    // Whitespace-only stop strings and repeated instruction blocks remain valid; only empty strings are refused.
    CompletionRequest.parse("{\"model\":\"m\",$turn,\"stop\":\" \"}".toByteArray())
    GenerationRequest.parse("{\"messages\":[{\"role\":\"system\",\"content\":\"s\"},{\"role\":\"user\",\"content\":\"a\"}]}".toByteArray())
    println("Request error checks passed: ${cases.size} actionable 400 messages; valid whitespace stop and leading instructions accepted")
}
