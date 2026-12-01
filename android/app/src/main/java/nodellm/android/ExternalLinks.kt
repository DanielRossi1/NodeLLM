package nodellm.android

/** Same policy as web/message-link.js: only http(s) with a host and no credentials may leave the app. */
object ExternalLinks {
    fun allowed(scheme: String?, host: String?, userInfo: String?): Boolean =
        scheme?.lowercase() in setOf("http", "https") && !host.isNullOrBlank() && userInfo == null
}
