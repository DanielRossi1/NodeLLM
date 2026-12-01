package nodellm.android

import nodellm.core.LoadMarker
import nodellm.core.LoadRecovery
import nodellm.core.LoadRecoveryVerdict
import nodellm.core.ProcessExitSource

/**
 * Verdict for the load of [fileName] that an earlier process left unfinished, or null when none was left for this file.
 * Consumes the marker and counts the interruption, so the next start sees the new count.
 */
internal fun interruptedLoadVerdict(fileName: String, marker: LoadMarker, exits: ProcessExitSource): LoadRecoveryVerdict? {
    val load = marker.interrupted()?.takeIf { it.fileName == fileName } ?: return null
    val verdict = LoadRecovery.decide(load, exits.recent(), marker.interruptions(fileName))
    marker.end()
    marker.noteInterruption(fileName)
    return verdict
}
