package nodellm.android

import android.content.Context
import nodellm.gateway.ChoiceSpeaker
import nodellm.gateway.NeuralSpeaker
import nodellm.gateway.SharedSpeaker
import nodellm.gateway.Speaker

/**
 * The one speaking choice of the phone: the app's own voice model ([NeuralSpeaker], synthesis jobs of the master in the global queue) when one is
 * active and loadable, the platform TextToSpeech engine (when a phone has one) otherwise. Hands-free and the page's read-aloud share one instance
 * ([acquire], reference counted) through [SharedSpeaker], so only one AudioTrack owner exists and the two never play together: the hands-free answer
 * takes precedence over a read-aloud.
 */
internal class AppSpeaker private constructor(context: Context, private val node: NodeRuntime) {
    private val platform = AndroidSpeaker(context)
    private val neural = NeuralSpeaker(node.tts, node.master, ::AndroidPcmPlayer)
    private val shared = SharedSpeaker(ChoiceSpeaker(neural, { node.tts.unavailable() == null }, platform))
    private var users = 0

    /** The hands-free answer's lane. */
    val handsFree: Speaker get() = shared.handsFree
    /** The page's read-aloud lane. */
    val page: Speaker get() = shared.page

    /** True when the app's own voice speaks, so the page needs no platform voice for its language. */
    val appVoiceReady: () -> Boolean = { node.tts.unavailable() == null }

    /** Ends one user's hold; the engine and the audio are released with the last one. */
    fun release() {
        val last = synchronized(Companion) { users -= 1; (users <= 0).also { if (it && current === this) current = null } }
        if (last) { platform.release(); neural.close() }
    }

    companion object {
        private var current: AppSpeaker? = null

        /** The speaker of [node] (one per node), counting this caller as a user until it calls [release]. */
        fun acquire(context: Context, node: NodeRuntime): AppSpeaker = synchronized(this) {
            (current?.takeIf { it.node === node } ?: AppSpeaker(context.applicationContext, node).also { current = it }).also { it.users += 1 }
        }
    }
}
