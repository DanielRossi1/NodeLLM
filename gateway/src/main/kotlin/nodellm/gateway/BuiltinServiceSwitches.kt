package nodellm.gateway

/** One service as the master sees it: its switch, the Android permission now, and whether the last ON request was refused. */
data class ServiceState(val service: BuiltinService, val enabled: Boolean, val permissionGranted: Boolean, val requestDenied: Boolean)

/** What a switch change did: [PERMISSION_NEEDED] leaves the switch unchanged until Android answers the request. */
enum class SwitchChange { CHANGED, PERMISSION_NEEDED }

/**
 * The owner's per-service switches, kept in builtin.json. A switch turns ON only when Android grants the permission at that
 * moment; otherwise the caller asks Android and reports the answer through [completeRequest]. A refused request is remembered
 * for the page until the owner tries again or turns the switch off. Callers hold the registry lock.
 */
internal class BuiltinServiceSwitches(private val settings: BuiltinSettingsFile, private val permissions: ServicePermissions) {
    private val refused = mutableSetOf<BuiltinService>()

    fun switchedOn(): Set<BuiltinService> = settings.read().services.mapNotNull(BuiltinService::named).toSet()

    fun states(): List<ServiceState> {
        val on = switchedOn()
        return BuiltinService.entries.map { ServiceState(it, it in on, permissions.granted(it), it in refused) }
    }

    fun set(service: BuiltinService, on: Boolean): SwitchChange {
        if (on && !permissions.granted(service)) return SwitchChange.PERMISSION_NEEDED
        save(service, on)
        refused.remove(service)
        return SwitchChange.CHANGED
    }

    /** Android answered the request: ON when it granted the permission, otherwise OFF and the refusal is kept for the page. */
    fun completeRequest(service: BuiltinService) {
        val granted = permissions.granted(service)
        save(service, granted)
        if (granted) refused.remove(service) else refused.add(service)
    }

    private fun save(service: BuiltinService, on: Boolean) {
        val current = settings.read()
        settings.write(current.copy(services = if (on) current.services + service.wireName else current.services - service.wireName))
    }
}
