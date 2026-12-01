package nodellm.core

object ServerPorts {
    const val DEFAULT = 8080
    fun migrate(previous: Int?, explicitlyConfigured: Boolean): Int {
        if (previous == null || previous !in 1024..65535) return DEFAULT
        return if (!explicitlyConfigured && previous == 8443) DEFAULT else previous
    }
}
