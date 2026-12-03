package com.leith.marketsift

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Works out where the search centre is (GPS or a typed suburb) and how far each listing's
 * suburb is from it. Uses the phone's own geocoder; results are cached so each suburb is
 * looked up once.
 */
class Geo(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("geo", Context.MODE_PRIVATE)
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashSet<String>()
    private val geocoder = Geocoder(ctx, Locale("en", "AU"))

    /** Cached lat/lng for a place name, or null if not looked up yet. "x" in the cache = not found. */
    fun cached(place: String): DoubleArray? {
        val v = prefs.getString(key(place), null) ?: return null
        if (v == "x") return NOT_FOUND
        val p = v.split(","); return doubleArrayOf(p[0].toDouble(), p[1].toDouble())
    }

    fun lookup(place: String, done: (DoubleArray?) -> Unit) {
        cached(place)?.let { done(if (it === NOT_FOUND) null else it); return }
        val k = key(place)
        if (!pending.add(k)) return
        exec.execute {
            val r = try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocationName(withCountry(place), 1)?.firstOrNull()
            } catch (e: Exception) { null }
            val v = if (r != null) doubleArrayOf(r.latitude, r.longitude) else null
            // only cache a miss if the geocoder service answered (avoid caching network failures)
            if (v != null) prefs.edit().putString(k, "${v[0]},${v[1]}").apply()
            else if (Geocoder.isPresent()) prefs.edit().putString(k, "x").apply()
            main.post { pending.remove(k); done(v) }
        }
    }

    @SuppressLint("MissingPermission")
    fun myLocation(done: (DoubleArray?) -> Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = lm.getProviders(true)
        var best: Location? = null
        for (p in providers) {
            val l = try { lm.getLastKnownLocation(p) } catch (e: SecurityException) { null } ?: continue
            if (best == null || l.time > best.time) best = l
        }
        val fresh = best != null && System.currentTimeMillis() - best.time < 30 * 60 * 1000
        if (fresh) { done(doubleArrayOf(best!!.latitude, best.longitude)); return }
        val provider = when {
            providers.contains(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            providers.contains(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) { done(best?.let { doubleArrayOf(it.latitude, it.longitude) }); return }
        var answered = false
        val fallback = best
        main.postDelayed({ if (!answered) { answered = true; done(fallback?.let { doubleArrayOf(it.latitude, it.longitude) }) } }, 12000)
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, ctx.mainExecutor) { l ->
                    if (!answered) { answered = true; done((l ?: fallback)?.let { doubleArrayOf(it.latitude, it.longitude) }) }
                }
            } else {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, { l: Location ->
                    if (!answered) { answered = true; done(doubleArrayOf(l.latitude, l.longitude)) }
                }, Looper.getMainLooper())
            }
        } catch (e: SecurityException) { answered = true; done(null) }
    }

    fun km(a: DoubleArray, b: DoubleArray): Double {
        val r = FloatArray(1)
        Location.distanceBetween(a[0], a[1], b[0], b[1], r)
        return r[0] / 1000.0
    }

    /** Best-guess place name for showing the search centre. */
    fun placeName(p: DoubleArray, done: (String) -> Unit) {
        exec.execute {
            val n = try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(p[0], p[1], 1)?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
            } catch (e: Exception) { null }
            main.post { done(n ?: "your location") }
        }
    }

    private fun key(p: String) = "g:" + p.trim().lowercase()
    private fun withCountry(p: String): String = if (p.contains("australia", true)) p else "$p, Australia"

    companion object { val NOT_FOUND = doubleArrayOf(Double.NaN, Double.NaN) }
}
