package nodellm.gateway

/** HTTP-only envelope: never pass deadline controls to model parameters, templates or tools. */
internal data class JobSubmission(val body: ByteArray, val timeoutMillis: Long) {
    companion object {
        fun parse(body: ByteArray): JobSubmission {
            val data = JsonInput.objectFrom(body)
            val timeout = data.remove("timeoutMillis")?.let { value ->
                require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
                value.asBigDecimal.longValueExact()
            } ?: JobDeadline.DEFAULT_MILLIS
            JobDeadline.validate(timeout)
            return JobSubmission(data.toString().toByteArray(), timeout)
        }
    }
}
