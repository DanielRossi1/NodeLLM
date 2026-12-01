package nodellm.gateway

/** Truncates by Unicode code point so a UTF-16 surrogate pair is never split. */
internal fun String.takeCodePoints(limit: Int): String {
    require(limit >= 0)
    val end = offsetByCodePoints(0, minOf(limit, codePointCount(0, length)))
    return substring(0, end)
}
