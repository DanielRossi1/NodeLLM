package nodellm.android
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
object Observed {
    val exits = AtomicInteger(); val closes = AtomicInteger(); val kills = AtomicInteger()
    val uncaught = AtomicInteger(); var finished = CountDownLatch(1)
}
class NodeService : android.app.Service()
class Closeable { fun close() { Observed.closes.incrementAndGet() } }
class Repository { fun pauseDownload() {} }
class Control { val modelRepository = Repository() }
class Server { fun stop() {} }
class NodeRuntime {
    var exitListener: (() -> Unit)? = null
    val control = Control(); val conversations = Closeable(); val toolBroker = Closeable(); val engine = Closeable()
    var server: Server? = Server(); var status = "Running"
}
