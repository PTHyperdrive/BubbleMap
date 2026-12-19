package dev.bubblemap.route

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.util.Log
import dev.bubblemap.Prefs
import dev.bubblemap.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Our own motorbike route, drawn on the Bubble map: Valhalla (FOSSGIS public server, OpenStreetMap data,
 * motor_scooter costing). Fair use: one request per destination / reroute, never more than one per 15 s.
 */
object RouteManager {
    private const val TAG = "BubbleRoute"
    private const val ENDPOINT = "https://valhalla1.openstreetmap.de/route"
    const val USER_AGENT = "BubbleMap/0.1 (personal build)"
    private const val OFF_ROUTE_M = 50.0
    private const val ARRIVED_M = 35.0
    private const val MIN_REROUTE_GAP_MS = 15_000L

    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var lastFix: Location? = null
    @Volatile private var inFlight = false
    @Volatile private var lastRequestAt = 0L
    private var offCount = 0

    @Volatile private var app: Context? = null

    private fun str(id: Int, vararg args: Any): String = app?.getString(id, *args) ?: ""

    fun init(ctx: Context) {
        app = ctx.applicationContext
        if (RouteState.destination.value == null) Prefs.loadDestination(ctx)?.let { RouteState.destination.value = it }
        val d = RouteState.destination.value
        if (d == null) RouteState.status.value = str(R.string.route_none)
        else if (RouteState.route.value == null && !inFlight) request(lastFix ?: lastKnown(ctx))
    }

    fun setDestination(ctx: Context, d: Destination) {
        Prefs.saveDestination(ctx, d)
        RouteState.destination.value = d
        RouteState.route.value = null
        RouteState.status.value = str(R.string.route_routing, d.name)
        lastRequestAt = 0L
        request(lastFix ?: lastKnown(ctx))
    }

    fun clear(ctx: Context, why: String? = null) {
        Prefs.clearDestination(ctx)
        RouteState.destination.value = null
        RouteState.route.value = null
        RouteState.remainingM = null
        RouteState.status.value = why ?: str(R.string.route_none)
    }

    /** Every location fix from the map: progress, arrival, off-route detection, reroute. */
    fun onFix(ctx: Context, loc: Location) {
        lastFix = loc
        val d = RouteState.destination.value ?: return
        if (distanceM(loc.latitude, loc.longitude, d.lat, d.lng) < ARRIVED_M) {
            clear(ctx, str(R.string.route_arrived, d.name))
            return
        }
        val r = RouteState.route.value
        if (r == null || r.dest != d) {
            if (!inFlight && SystemClock.uptimeMillis() - lastRequestAt > MIN_REROUTE_GAP_MS) request(loc)
            return
        }
        val (idx, off) = nearest(r, loc.latitude, loc.longitude, RouteState.progressIndex)
        RouteState.progressIndex = idx
        RouteState.remainingM = (r.lengthM - r.cum[idx]).coerceAtLeast(0.0)
        if (off > OFF_ROUTE_M && loc.accuracy < 35f) offCount++ else offCount = 0
        if (offCount >= 3 && !inFlight && SystemClock.uptimeMillis() - lastRequestAt > MIN_REROUTE_GAP_MS) {
            offCount = 0
            RouteState.status.value = str(R.string.route_rerouting)
            request(loc)
        }
    }

    private fun request(origin: Location?) {
        val d = RouteState.destination.value ?: return
        if (origin == null) {
            RouteState.status.value = str(R.string.route_wait_fix, d.name)
            return
        }
        inFlight = true
        lastRequestAt = SystemClock.uptimeMillis()
        exec.execute {
            try {
                val r = fetch(origin.latitude, origin.longitude, d)
                RouteState.progressIndex = 0
                RouteState.remainingM = r.lengthM
                RouteState.route.value = r
                RouteState.status.value = str(R.string.route_summary, r.lengthM / 1000, (r.timeS / 60).toInt(), d.name)
                Log.i(TAG, "route ok: ${r.size} points, ${RouteState.status.value}")
            } catch (t: Throwable) {
                Log.w(TAG, "route failed", t)
                RouteState.status.value = str(R.string.route_failed, t.javaClass.simpleName)
            } finally {
                inFlight = false
            }
        }
    }

    private fun fetch(lat: Double, lng: Double, d: Destination): Route {
        val body = JSONObject()
            .put("locations", JSONArray()
                .put(JSONObject().put("lat", lat).put("lon", lng))
                .put(JSONObject().put("lat", d.lat).put("lon", d.lng)))
            .put("costing", "motor_scooter")
            .put("units", "kilometers")
            .put("directions_options", JSONObject().put("narrative", false))
        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
        conn.disconnect()
        check(code in 200..299) { "HTTP $code ${text.take(120)}" }
        val trip = JSONObject(text).getJSONObject("trip")
        val lats = ArrayList<Double>()
        val lngs = ArrayList<Double>()
        val legs = trip.getJSONArray("legs")
        for (i in 0 until legs.length()) decodePolyline6(legs.getJSONObject(i).getString("shape"), lats, lngs)
        val cum = DoubleArray(lats.size)
        for (i in 1 until lats.size) cum[i] = cum[i - 1] + distanceM(lats[i - 1], lngs[i - 1], lats[i], lngs[i])
        return Route(lats.toDoubleArray(), lngs.toDoubleArray(), cum, trip.getJSONObject("summary").getDouble("time"), d)
    }

    /** Google/Valhalla encoded polyline with 1e6 precision. */
    private fun decodePolyline6(s: String, lats: MutableList<Double>, lngs: MutableList<Double>) {
        var i = 0
        var lat = 0L
        var lng = 0L
        while (i < s.length) {
            for (axis in 0..1) {
                var shift = 0
                var result = 0L
                var b: Int
                do {
                    b = s[i++].code - 63
                    result = result or ((b and 0x1f).toLong() shl shift)
                    shift += 5
                } while (b >= 0x20)
                val delta = if (result and 1L != 0L) (result shr 1).inv() else result shr 1
                if (axis == 0) lat += delta else lng += delta
            }
            lats += lat / 1e6
            lngs += lng / 1e6
        }
    }

    /**
     * Nearest route segment to (lat, lng): returns the index of the segment's start vertex and the distance in
     * metres. Searches a window ahead of [hint] first (riders move forward), the whole route if that's far.
     */
    fun nearest(r: Route, lat: Double, lng: Double, hint: Int): Pair<Int, Double> {
        fun scan(from: Int, to: Int): Pair<Int, Double> {
            var best = from
            var bestD = Double.MAX_VALUE
            for (i in from until to) {
                val dd = segmentDistanceM(lat, lng, r.lats[i], r.lngs[i], r.lats[i + 1], r.lngs[i + 1])
                if (dd < bestD) {
                    bestD = dd
                    best = i
                }
            }
            return best to bestD
        }
        if (r.size < 2) return 0 to (if (r.size == 1) distanceM(lat, lng, r.lats[0], r.lngs[0]) else Double.MAX_VALUE)
        val lo = (hint - 5).coerceAtLeast(0)
        val hi = (hint + 300).coerceAtMost(r.size - 1)
        val local = scan(lo, hi)
        return if (local.second < OFF_ROUTE_M) local else scan(0, r.size - 1)
    }

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val k = cos(Math.toRadians((lat1 + lat2) / 2))
        val dx = (lng2 - lng1) * 111_320.0 * k
        val dy = (lat2 - lat1) * 110_540.0
        return sqrt(dx * dx + dy * dy)
    }

    private fun segmentDistanceM(lat: Double, lng: Double, aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val k = cos(Math.toRadians(lat)) * 111_320.0
        val ax = (aLng - lng) * k
        val ay = (aLat - lat) * 110_540.0
        val bx = (bLng - lng) * k
        val by = (bLat - lat) * 110_540.0
        val vx = bx - ax
        val vy = by - ay
        val len2 = vx * vx + vy * vy
        val t = if (len2 == 0.0) 0.0 else (-(ax * vx + ay * vy) / len2).coerceIn(0.0, 1.0)
        val px = ax + t * vx
        val py = ay + t * vy
        return sqrt(px * px + py * py)
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(ctx: Context): Location? {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }
}
