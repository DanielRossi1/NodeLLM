package nodellm.core

/**
 * Counts the started-and-not-yet-stopped instances of the app's activity. Android can start a new instance before the old one stops
 * (recreation, a second task), so "visible" is true while any instance is started: a late stop of an old instance must not clear it.
 */
class VisibleInstances {
    private var started = 0
    val visible: Boolean @Synchronized get() = started > 0

    /** An instance reached onStart; returns whether the app is now visible. */
    @Synchronized fun started(): Boolean { started++; return true }

    /** An instance reached onStop; returns whether the app is still visible through another instance. A stop without a start is ignored. */
    @Synchronized fun stopped(): Boolean { if (started > 0) started--; return started > 0 }
}
