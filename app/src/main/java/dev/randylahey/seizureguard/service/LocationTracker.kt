package dev.randylahey.seizureguard.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Location via the plain AOSP LocationManager — deliberately NOT
 * FusedLocationProviderClient, which requires Google Play services.
 *
 * This app has to work on GrapheneOS in a profile with no Play services at all,
 * so the whole location path stays on framework APIs.
 */
class LocationTracker(private val context: Context) : LocationListener {

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var best: Location? = null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    fun start() {
        if (!hasPermission()) {
            Log.w(TAG, "no location permission; alerts will say location unavailable")
            return
        }
        // Seed with whatever the system already knows so an alert in the first
        // 30 seconds still carries a position.
        providers().forEach { p ->
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { consider(it) }
        }
        providers().forEach { p ->
            runCatching {
                lm.requestLocationUpdates(p, 30_000L, 25f, this, Looper.getMainLooper())
            }.onFailure { Log.w(TAG, "provider $p unavailable: ${it.message}") }
        }
    }

    fun stop() {
        runCatching { lm.removeUpdates(this) }
    }

    /** Best known location, or null if it's too stale to be worth sending. */
    fun current(maxAgeMs: Long = 15 * 60_000L): Location? =
        best?.takeIf { System.currentTimeMillis() - it.time <= maxAgeMs }

    override fun onLocationChanged(location: Location) = consider(location)

    @Deprecated("Required by LocationListener on API < 30")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    /** Prefer newer fixes; among similar ages prefer the more accurate one. */
    private fun consider(loc: Location) {
        val cur = best
        if (cur == null) { best = loc; return }
        val newer = loc.time > cur.time
        val muchNewer = loc.time - cur.time > 60_000
        val moreAccurate = loc.hasAccuracy() && (!cur.hasAccuracy() || loc.accuracy < cur.accuracy)
        if (muchNewer || (newer && moreAccurate)) best = loc
    }

    private fun providers(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

    private companion object { const val TAG = "SG/Location" }
}
