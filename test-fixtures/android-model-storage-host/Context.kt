package android.content

/** Host stand-in only: the system-service lookup that production code uses; subclasses supply the services. */
open class Context { open fun <T> getSystemService(type: Class<T>): T? = null }
