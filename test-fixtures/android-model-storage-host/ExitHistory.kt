package nodellm.android

import nodellm.core.ProcessExit
import nodellm.core.ProcessExitSource

/** Explicit host stand-in for the platform exit history: [exits] null models API below 30. */
class FixtureExitHistory(var exits: List<ProcessExit>? = null) : ProcessExitSource {
    override fun recent(): List<ProcessExit>? = exits
}
