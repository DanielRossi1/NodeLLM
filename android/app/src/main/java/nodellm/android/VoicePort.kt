package nodellm.android

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import nodellm.gateway.DictationProtocol
import nodellm.gateway.HandsFreeCommand
import nodellm.gateway.HandsFreeOutput
import nodellm.gateway.HandsFreeProtocol
import nodellm.gateway.HandsFreeSession
import nodellm.gateway.HandsFreeState
import nodellm.gateway.VoiceTurnPump

/**
 * Voice channel for the master's page, built like [SpeechPort]: a WebMessagePort is posted only to the https://nodellm.local
 * origin after each load, no JavascriptInterface. The page sends JSON commands (docs/speech.md); audio never crosses the port:
 * the microphone is captured here and the voice turn runs in this process as the master. Two features share the port and the
 * microphone gate: hands-free ([HandsFreeSession]) and dictation ([PhoneDictation]); they never run together. A new page load,
 * [release] or any stop condition ends the session and frees the microphone. Commands run in order on one worker thread, never on the UI thread.
 * Stop commands run on their own thread ([controls]): a start can block for seconds probing microphone routes, and a stop must not queue behind it.
 * A start queued before a stop is dropped when it runs (epoch).
 */
class VoicePort(private val context: Context, private val node: NodeRuntime, private val requestPermission: (Int) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val commands = Executors.newSingleThreadExecutor { Thread(it, "nodellm-handsfree-command").apply { isDaemon = true } }
    private val controls = Executors.newSingleThreadExecutor { Thread(it, "nodellm-handsfree-control").apply { isDaemon = true } }
    private val epoch = AtomicInteger()
    @Volatile private var port: WebMessagePort? = null
    /** The app's own voice model speaks when one is active and loadable; the platform engine (when a phone has one) is the fallback. */
    private val appSpeaker = AppSpeaker.acquire(context, node)
    private val speaker = appSpeaker.handsFree
    private var awaitingPermission: HandsFreeCommand.Start? = null

    private val output = object : HandsFreeOutput {
        override fun state(state: HandsFreeState, message: String?, extras: Map<String, Any?>) = send(HandsFreeProtocol.stateMessage(state, message, extras))
        override fun voiceEvent(name: String, data: Map<String, Any?>) = send(HandsFreeProtocol.eventMessage(name, data))
        override fun level(dbfs: Double) = send(HandsFreeProtocol.levelMessage(dbfs))
    }

    private val session = HandsFreeSession(
        capture = AndroidAudioCapture(context, node.microphoneGate, { node.visible }),
        turns = VoiceTurnPump({ audio, language, request, session -> node.gateway.startVoiceTurn(node.master, audio, language, request, session) }, node.gateway::voiceTurnFinished),
        speaker = speaker, output = output, speechPin = { val stt = node.speechEngine.pin().also { node.speechEngine.warm() }; val voice = node.ttsEngine.pin(); AutoCloseable { stt.close(); voice.close() } },
        log = { android.util.Log.i("NodeLLM.HandsFree", it) })

    private val dictation = PhoneDictation(context, node, commands, controls,
        handsFreeListening = { session.current.let { it != HandsFreeState.IDLE && it != HandsFreeState.ERROR } },
        send = { text -> send(text) }, requestPermission = requestPermission)

    /** UI thread, after every load of the local origin: the previous page is gone, so its session ends before the new port opens. */
    fun attach(web: WebView) {
        port?.close()
        port = null
        awaitingPermission = null
        dictation.stopAll()
        stopHandsFree()
        val (local, remote) = web.createWebMessageChannel()
        local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(source: WebMessagePort, message: WebMessage) { receive(message.data) }
        }, main)
        port = local
        web.postWebMessage(WebMessage(HandsFreeProtocol.HANDSHAKE, arrayOf(remote)), Uri.parse(ORIGIN))
    }

    /** UI thread, activity destroyed. */
    fun release() {
        port?.close(); port = null
        awaitingPermission = null
        dictation.stopAll()
        stopHandsFree()
        controls.shutdown()
        commands.shutdown()
        appSpeaker.release()
    }

    /** UI thread: the answer of the RECORD_AUDIO prompt requested for a pending dictation or hands-free start. */
    fun permissionResult(granted: Boolean) {
        dictation.permissionResult(granted)
        val pending = awaitingPermission ?: return
        awaitingPermission = null
        if (granted) startLater(pending)
        else output.state(HandsFreeState.ERROR, AndroidAudioCapture.NO_PERMISSION.replace("is needed for hands-free", "was denied, so hands-free cannot listen"), emptyMap())
    }

    private fun receive(data: String?) {
        dictationCommand(data)?.let { dictation.receive(it); return }
        val command = try { HandsFreeProtocol.parse(data) } catch (_: IllegalArgumentException) { return }
        when (command) {
            is HandsFreeCommand.Start -> {
                if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startLater(command)
                else { awaitingPermission = command; requestPermission(PERMISSION_REQUEST) }
            }
            is HandsFreeCommand.UpdateRequest -> commands.execute { session.updateRequest(command.request) }
            is HandsFreeCommand.Wait -> commands.execute { session.wait(command.reason) }
            HandsFreeCommand.Resume -> commands.execute { session.resume() }
            HandsFreeCommand.Stop -> { awaitingPermission = null; stopHandsFree() }
        }
    }

    private fun startLater(command: HandsFreeCommand.Start) {
        val at = epoch.get()
        commands.execute { if (epoch.get() == at) startHandsFree(command) }
    }

    private fun stopHandsFree() { epoch.incrementAndGet(); controls.execute { session.stop() } }

    /** Runs on the commands thread: hands-free never starts while dictation holds the microphone. */
    private fun startHandsFree(command: HandsFreeCommand.Start) {
        if (dictation.active) dictation.refuseHandsFree() else session.start(command.language, command.request)
    }

    private fun dictationCommand(data: String?) = try { DictationProtocol.parse(data) } catch (_: IllegalArgumentException) { null }

    private fun send(text: String) { port?.postMessage(WebMessage(text)) }

    companion object {
        /** Request code of the RECORD_AUDIO prompt; the service prompts use 40 and up by service ordinal, the camera 17. */
        const val PERMISSION_REQUEST = 90
        private const val ORIGIN = "https://nodellm.local"
    }
}
