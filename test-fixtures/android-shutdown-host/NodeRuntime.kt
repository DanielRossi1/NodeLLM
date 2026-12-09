package nodellm.android
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
object Observed {
    val exits = AtomicInteger(); val closes = AtomicInteger(); val kills = AtomicInteger(); val browserCloses = AtomicInteger()
    val uncaught = AtomicInteger(); var finished = CountDownLatch(1)
}
class NodeService : android.app.Service()
class Closeable { fun close() { Observed.closes.incrementAndGet() } }
class Repository { fun pauseDownload() {} }
class Control { val modelRepository = Repository() }
class Server { fun stop() {} }
/** Stand-in for gateway BrowserSessions (AutoCloseable): its close ends the live browser session. */
class BrowserSessions : AutoCloseable { override fun close() { Observed.browserCloses.incrementAndGet() } }
class NodeRuntime {
    var exitListener: (() -> Unit)? = null
    val control = Control(); val conversations = Closeable(); val toolBroker = Closeable(); val engine = Closeable()
    val browserSessions = BrowserSessions()
    var server: Server? = Server(); var status = "Running"
}
