package nodellm.android

import android.content.Context
import android.location.LocationManager
import nodellm.gateway.BuiltinService
import nodellm.gateway.LocationFix
import nodellm.gateway.LocationSource

/**
 * The newest stored fix of the network and passive providers, which work with ACCESS_COARSE_LOCATION. It never requests
 * updates, never asks for a fresh fix and never geocodes: a stored fix is read or nothing is.
 */
internal class AndroidLocationSource(private val context: Context, private val permissions: AndroidServicePermissions) : LocationSource {
    override fun lastKnown(): LocationFix? = permissions.guarded(BuiltinService.LOCATION) {
        val manager = context.getSystemService(LocationManager::class.java)
        val newest = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
        newest?.let { fix ->
            LocationFix(fix.latitude, fix.longitude, fix.accuracy.takeIf { fix.hasAccuracy() }, (System.currentTimeMillis() - fix.time).coerceAtLeast(0L))
        }
    }
}
