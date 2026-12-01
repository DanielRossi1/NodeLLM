package nodellm.android

import android.app.Application

class NodeApplication : Application() {
    // An isolated service must never initialize model storage, keys or the server.
    val node: NodeRuntime by lazy { NodeRuntime(this) }
}
