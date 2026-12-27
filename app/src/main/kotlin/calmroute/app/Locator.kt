package calmroute.app

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.icu.util.TimeZone
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import android.telephony.TelephonyManager
import calmroute.router.DriveSide
import calmroute.router.Geo
import calmroute.router.LatLng
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Blocking location lookups; call off the main thread. */
object Locator {
    fun allowed(context: Context) = context.checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED

    /** A rough idea of where the phone is, to prefer nearby matches when looking up a place. */
    @SuppressLint("MissingPermission")
    fun lastKnown(context: Context): LatLng? {
        if (!allowed(context)) return null
        val lm = context.service<LocationManager>()
        return lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }
            .maxByOrNull { it.elapsedRealtimeNanos }?.let { LatLng(it.latitude, it.longitude) }
    }

    @SuppressLint("MissingPermission")
    fun current(context: Context): Location {
        if (!allowed(context)) throw IOException("Precise location permission is needed to plan from where you are.")
        val lm = context.service<LocationManager>()
        val providers = lm.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
        if (providers.isEmpty()) throw IOException("Turn on location to plan a route.")
        fun ageS(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000
        val last = providers.mapNotNull { lm.getLastKnownLocation(it) }.minByOrNull { ageS(it) }
        if (last != null && ageS(last) < 5 && last.accuracy < 50) return last

        val provider = listOf("fused", LocationManager.GPS_PROVIDER).firstOrNull { it in providers } ?: providers.first()
        val latch = CountDownLatch(1)
        val cancel = CancellationSignal()
        var found: Location? = null
        lm.getCurrentLocation(provider, cancel, { it.run() }) { found = it; latch.countDown() }
        if (!latch.await(20, TimeUnit.SECONDS)) cancel.cancel()
        return found ?: last?.takeIf { ageS(it) < 120 }
            ?: throw IOException("Couldn't get your location. Try again with a clearer view of the sky.")
    }

    fun driveSide(context: Context, at: LatLng) = DriveSide.forCountry(country(context, at))

    /** Two-letter country code at [at], or the best guess at where the phone is. */
    fun country(context: Context, at: LatLng?): String {
        at?.let { countryAt(context, it) }?.let { return it }
        val phone = context.getSystemService(TelephonyManager::class.java)
        // The language setting comes last: plenty of phones outside the US are set to US English.
        return sequenceOf(phone?.networkCountryIso, phone?.simCountryIso, runCatching { TimeZone.getRegion(TimeZone.getDefault().id) }.getOrNull())
            .firstOrNull { it != null && it.length == 2 && it.all(Char::isLetter) }?.uppercase()
            ?: Locale.getDefault().country
    }

    private var lastLookup: Pair<LatLng, String>? = null

    @Suppress("DEPRECATION")
    private fun countryAt(context: Context, p: LatLng): String? {
        lastLookup?.let { (at, code) -> if (Geo.distance(at, p) < 5000) return code }
        return runCatching { Geocoder(context).getFromLocation(p.lat, p.lng, 1)?.firstOrNull()?.countryCode }.getOrNull()
            ?.also { lastLookup = p to it }
    }
}
