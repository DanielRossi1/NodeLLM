package nodellm.android

import android.content.Context
import android.content.pm.PackageManager
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import nodellm.gateway.DictationCode
import nodellm.gateway.DictationCommand
import nodellm.gateway.DictationOutput
import nodellm.gateway.DictationProtocol
import nodellm.gateway.DictationSession
import nodellm.gateway.DictationDevice
import nodellm.gateway.QueuedDictationTranscriber
import nodellm.gateway.SpeechLanguage

/**
 * Dictation for the master's page on the voice port (docs/speech.md, "Dictation"): the app records, the node transcribes once through
 * the global speech queue, and the page gets only the text. The page's commands run on the port's [commands] thread, so the session
 * calls never interleave with hands-free commands, except stop and cancel: they run on [controls], because a start
 * on [commands] can block for seconds probing microphone routes and a stop must not wait behind it. A start that was queued before a stop or cancel is
 * dropped when it finally runs (the epoch counter). RECORD_AUDIO is requested through [requestPermission] (the same prompt code as
 * hands-free) and the answer comes back through [permissionResult].
 */
internal class PhoneDictation(
    private val context: Context,
    private val node: NodeRuntime,
    private val commands: Executor,
    private val controls: Executor,
    private val handsFreeListening: () -> Boolean,
    private val send: (String) -> Unit,
    private val requestPermission: (Int) -> Unit,
) {
    private var awaitingPermission: DictationCommand.Start? = null
    private val epoch = AtomicInteger()

    private val output = object : DictationOutput {
        override fun level(dbfs: Double) = send(DictationProtocol.levelMessage(dbfs))
        override fun transcript(text: String) = send(DictationProtocol.transcriptMessage(text))
        override fun error(code: DictationCode, message: String) = send(DictationProtocol.errorMessage(code, message))
    }

    private val device = object : DictationDevice {
        override fun visible(): Boolean = node.visible
        override fun permitted(): Boolean = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        override fun handsFreeRunning(): Boolean = handsFreeListening()
    }

    private val session = DictationSession(
        capture = AndroidAudioCapture(context, node.microphoneGate, { node.visible }),
        transcriber = QueuedDictationTranscriber({ node.speech }, { node.control.modelRepository.activeSpeech() }, node.master,
            { identity -> SpeechLanguage.preferred(node.workspace.profile(identity.userId), node.phoneLanguage()) }),
        device = device, output = output, log = { android.util.Log.i("NodeLLM.Dictation", it) }, speechPin = { node.speechEngine.pin().also { node.speechEngine.warm() } })

    /** True while dictation holds or is about to hold the microphone. Read on the commands thread only. */
    val active: Boolean get() = session.active

    /** Hands-free refused a start because dictation is running. */
    fun refuseHandsFree() = output.error(DictationCode.MIC_BUSY, BUSY_WITH_DICTATION)

    /** Runs on the port's UI-side callback thread. */
    fun receive(command: DictationCommand) {
        when (command) {
            is DictationCommand.Start -> if (device.permitted() || !node.visible) startLater(command)
                else { awaitingPermission = command; requestPermission(PERMISSION_REQUEST_CODE) }
            DictationCommand.Stop -> { awaitingPermission = null; epoch.incrementAndGet(); controls.execute { session.stop() } }
            DictationCommand.Cancel -> { awaitingPermission = null; epoch.incrementAndGet(); controls.execute { session.cancel() } }
            DictationCommand.Query -> commands.execute {
                val capability = session.capability()
                if (!capability.available) android.util.Log.w("NodeLLM.Dictation", "speech library: ${AndroidSpeechLibrary.error() ?: "loaded"}")
                send(DictationProtocol.capabilityMessage(capability.available, capability.reason, capability.maxMs, capability.detail, capability.code))
            }
        }
    }

    /** UI thread: the answer of the RECORD_AUDIO prompt when a dictation start was waiting for it. Returns false when none was. */
    fun permissionResult(granted: Boolean): Boolean {
        val pending = awaitingPermission ?: return false
        awaitingPermission = null
        if (granted) startLater(pending)
        else output.error(DictationCode.PERMISSION_DENIED, DictationSession.NO_PERMISSION)
        return true
    }

    /** The page went away, the activity was destroyed or the app stopped: the recording and any queued job end. */
    fun stopAll() {
        awaitingPermission = null
        epoch.incrementAndGet()
        controls.execute { session.cancel() }
    }

    private fun startLater(command: DictationCommand.Start) {
        val at = epoch.get()
        commands.execute { if (epoch.get() == at) session.start(command.language, command.session) }
    }

    companion object {
        /** The RECORD_AUDIO prompt request code shared with hands-free (VoicePort.PERMISSION_REQUEST). */
        const val PERMISSION_REQUEST_CODE = VoicePort.PERMISSION_REQUEST
        const val BUSY_WITH_DICTATION = "Dictation is using the microphone. Finish or cancel it first."
    }
}
