package android.content
open class Context { fun startService(intent: Intent) {} }
class Intent(context: Context, cls: Class<*>) { fun setAction(action: String): Intent = this }
