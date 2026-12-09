package nodellm.android

import nodellm.core.LoadMarker
import nodellm.core.LoadRecovery
import nodellm.core.LoadRecoveryVerdict
import nodellm.core.ProcessExitSource

/**
 * Verdict for the load of [fileName] that an earlier process left unfinished, or null when none was left for this file.
 * Consumes the marker and counts the interruption in one transaction ([LoadMarker.takeInterrupted]).
 */
internal fun interruptedLoadVerdict(fileName: String, marker: LoadMarker, exits: ProcessExitSource): LoadRecoveryVerdict? {
    val (load, before) = marker.takeInterrupted(fileName) ?: return null
    return LoadRecovery.decide(load, exits.recent(), before)
}
