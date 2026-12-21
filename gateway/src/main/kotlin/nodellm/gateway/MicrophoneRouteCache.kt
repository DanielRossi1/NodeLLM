package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.RecordStore

/**
 * The microphone route that last delivered signal, kept per capture kind in one small JSON file so it survives a process restart and
 * every capture path (dictation, hands-free, microphone tools) starts from it. The file is tied to [fingerprint] (the platform build
 * fingerprint): after an OS update the stored routes are ignored and the device is probed again. A stored route is only a starting
 * point: [MicrophoneRouteSelector] still probes it and the caller [forget]s it when it turned silent or gave no data.
 *
 * A route chosen after a failure of better routes (for instance the echo-controlled one while another app held the microphone) must not
 * stay pinned: the rank of a route is its position in the current plan, and a stored route that is not the best-ranked is trusted for
 * only [REPROBE_EVERY_STARTS] starts or [REPROBE_AFTER_MILLIS], after which [startingRoute] returns null so the whole plan is probed
 * again, best first. A best-ranked route needs no re-probe and costs no write. Reads and writes are serialised; a missing or
 * unreadable file means "nothing cached"; the file is replaced atomically and only when its content changes.
 */
class MicrophoneRouteCache(private val records: RecordStore, private val name: String, private val fingerprint: String) {
    private val lock = Any()

    /** The stored route of [kind] to try first for [plan] (best first), or null: nothing stored, not in the plan, or a re-probe is due. */
    fun startingRoute(kind: String, plan: List<CaptureRoute>, nowMillis: Long): CaptureRoute? = synchronized(lock) {
        val root = load()
        val entry = root.getAsJsonObject(ROUTES)?.getAsJsonObject(kind) ?: return null
        val route = route(entry) ?: return null
        val rank = plan.indexOf(route)
        if (rank < 0) return null
        if (rank == 0) return route
        val starts = entry.get(STARTS)?.asInt ?: 0
        val probedAt = entry.get(PROBED_AT)?.asLong ?: 0L
        if (starts + 1 >= REPROBE_EVERY_STARTS || nowMillis - probedAt >= REPROBE_AFTER_MILLIS || nowMillis < probedAt) return null
        entry.addProperty(STARTS, starts + 1)
        save(root)
        route
    }

    /** Stores [route] as the route that delivered signal for [kind] after a probe of [plan]. Nothing is written when it changes nothing. */
    fun remember(kind: String, plan: List<CaptureRoute>, route: CaptureRoute, nowMillis: Long) = synchronized(lock) {
        val root = load()
        val routes = root.getAsJsonObject(ROUTES) ?: JsonObject().also { root.add(ROUTES, it) }
        val existing = routes.getAsJsonObject(kind)
        if (plan.indexOf(route) == 0 && existing != null && route(existing) == route) return
        routes.add(kind, JsonObject().apply {
            addProperty("source", route.source); addProperty("rate", route.rate); addProperty("label", route.label)
            addProperty(PROBED_AT, nowMillis); addProperty(STARTS, 0)
        })
        save(root)
    }

    fun forget(kind: String) = synchronized(lock) {
        val root = load()
        if (root.getAsJsonObject(ROUTES)?.remove(kind) != null) save(root)
    }

    private fun route(entry: JsonObject): CaptureRoute? =
        runCatching { CaptureRoute(entry.get("source").asInt, entry.get("rate").asInt, entry.get("label").asString) }.getOrNull()

    /** The stored document when it belongs to this build, else a fresh one. */
    private fun load(): JsonObject {
        val stored = runCatching { JsonParser.parseString(records.read(name)!!.decodeToString()).asJsonObject }.getOrNull()
        if (stored != null && stored.get(FINGERPRINT)?.asString == fingerprint) return stored
        return JsonObject().apply { addProperty(FINGERPRINT, fingerprint) }
    }

    private fun save(root: JsonObject) {
        try {
            check(records.create()) { "The microphone route cache could not be saved." }
            records.writeAtomic(name, root.toString().toByteArray(), "The microphone route cache could not be saved.")
        } catch (_: RuntimeException) { /* a cache that cannot be written only costs one probe next time */ }
        catch (_: java.io.IOException) { }
    }

    companion object {
        /** A stored route that is not the best-ranked is trusted until the start with this number after the probe that stored it (so one less than this many starts), then the plan is probed again. */
        const val REPROBE_EVERY_STARTS = 10
        const val REPROBE_AFTER_MILLIS = 24L * 60 * 60 * 1000
        private const val FINGERPRINT = "fingerprint"
        private const val ROUTES = "routes"
        private const val PROBED_AT = "probedAt"
        private const val STARTS = "starts"
    }
}
