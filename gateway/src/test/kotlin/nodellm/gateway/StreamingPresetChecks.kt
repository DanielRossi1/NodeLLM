package nodellm.gateway

import nodellm.core.*

/** The streaming flag is a master preset field: optional, boolean, defaults to resident loading. */
fun main() {
    val base = """{"contextSize":2048,"threads":2,"systemPrompt":"","generation":{}"""
    check(!SamplingJson.preset(JsonInput.objectFrom("$base}".toByteArray())).streaming)
    check(SamplingJson.preset(JsonInput.objectFrom("$base,\"streaming\":true}".toByteArray())).streaming)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("$base,\"streaming\":\"yes\"}".toByteArray())) }.isFailure)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("$base,\"streaming\":1}".toByteArray())) }.isFailure)
    println("Streaming preset checks passed: optional boolean field, default resident, invalid types rejected")
}
