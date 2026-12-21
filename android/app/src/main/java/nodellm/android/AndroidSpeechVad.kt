package nodellm.android

import android.content.Context
import nodellm.gateway.SpeechVadInstall
import nodellm.gateway.SpeechVadPin
import nodellm.gateway.SpeechVadSource
import nodellm.gateway.SpeechVadState
import java.io.File
import java.io.IOException

/**
 * The Silero VAD model packaged in the APK under `stt/` (staged by tools/build-native.sh from tools/fetch-stt-vad.py). It is
 * copied once to app-private storage and checked against its pin before each engine load. When the asset is absent (a build
 * that did not stage it), speech still works with VAD off, and Status reports it.
 */
class AndroidSpeechVad(private val context: Context) : SpeechVadSource {
    private val storage by lazy { AndroidSpeechVadStorage(File(context.filesDir, ASSET_DIRECTORY)) }

    private fun pin(): SpeechVadPin? = try {
        context.assets.open("$ASSET_DIRECTORY/${SpeechVadPin.PROPERTIES}").use { SpeechVadPin.parse(it.bufferedReader().readText()) }
    } catch (_: IOException) {
        null
    }

    /** Availability only: the asset is present. The copy and its check happen in [resolve], on the first load. */
    override fun probe(): SpeechVadState {
        val pin = pin() ?: return SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED)
        return SpeechVadState.Ready(storage.locate(pin.file))
    }

    override fun resolve(): SpeechVadState {
        val pin = pin() ?: return SpeechVadState.Missing(SpeechVadInstall.NOT_PACKAGED)
        return SpeechVadInstall.install(pin, storage) { context.assets.open("$ASSET_DIRECTORY/${pin.file}") }
    }

    private companion object {
        const val ASSET_DIRECTORY = "stt"
    }
}
