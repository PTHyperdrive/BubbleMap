package dev.bubblemap.route

import android.net.Uri
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Turns what Google Maps shares ("Chợ Bến Thành\nLê Lợi, Quận 1…\nhttps://maps.app.goo.gl/xyz"), a geo: URI
 * or plain "lat,lng" text into a destination. Short links are followed redirect by redirect until a URL
 * carries coordinates; as a last resort the name/address goes to OpenStreetMap's Nominatim geocoder.
 * Blocking: call off the main thread.
 */
object ShareParser {
    private const val NUM = """(-?\d{1,3}\.\d+)"""
    private val PATTERNS = listOf(
        Regex("""!3d$NUM!4d$NUM"""),                                       // exact place pin
        Regex("""[?&](?:q|ll|query|destination|daddr|center)=$NUM(?:,|%2C)\s*\+?$NUM"""),
        Regex("""/(?:place|search|dir/[^/]*)/$NUM,\+?$NUM"""),
        Regex("""geo:$NUM,$NUM"""),
        Regex("""@$NUM,$NUM"""),                                           // map viewport centre
        Regex("""^\s*$NUM\s*,\s*$NUM\s*$""", RegexOption.MULTILINE),
    )
    private val URL_RE = Regex("""https?://\S+""")

    fun resolve(text: String): Destination? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val textLines = lines.filterNot { URL_RE.containsMatchIn(it) }
        var name = textLines.firstOrNull()
        coords(text)?.let { return Destination(name ?: "Shared place", it.first, it.second) }

        val url = URL_RE.find(text)?.value
        if (url != null) {
            var current: String = url
            for (hop in 0 until 6) {
                coords(current)?.let { c -> return Destination(name ?: placeName(current) ?: "Shared place", c.first, c.second) }
                if (name == null) name = placeName(current)
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) BubbleMap")
                }
                val code = conn.responseCode
                val next = conn.getHeaderField("Location")
                if (code in 300..399 && next != null) {
                    conn.disconnect()
                    current = URL(URL(current), next).toString()
                } else {
                    val body = runCatching {
                        conn.inputStream.bufferedReader().use { r ->
                            val buf = CharArray(300_000)
                            val n = r.read(buf)
                            if (n > 0) String(buf, 0, n) else ""
                        }
                    }.getOrDefault("")
                    conn.disconnect()
                    coords(body)?.let { c -> return Destination(name ?: "Shared place", c.first, c.second) }
                    break
                }
            }
        }
        // Geocode the name + address lines.
        val query = textLines.take(2).joinToString(", ").ifBlank { name ?: return null }
        return geocode(query)?.let { Destination(name ?: query, it.first, it.second) }
    }

    fun fromGeoUri(uri: Uri): Destination? {
        val ssp = uri.schemeSpecificPart ?: return null
        val q = uri.getQueryParameter("q")
        val label = q?.substringAfter('(', "")?.substringBefore(')')?.takeIf { it.isNotBlank() }
        val c = coords("geo:$ssp") ?: q?.let { coords(it) } ?: return null
        if (c.first == 0.0 && c.second == 0.0) return null
        return Destination(label ?: "Shared place", c.first, c.second)
    }

    private fun coords(s: String): Pair<Double, Double>? {
        for (p in PATTERNS) {
            val m = p.find(s) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull() ?: continue
            val lng = m.groupValues[2].toDoubleOrNull() ?: continue
            if (lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)) return lat to lng
        }
        return null
    }

    private fun placeName(url: String): String? =
        Regex("""/place/([^/@?]+)""").find(url)?.groupValues?.get(1)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.takeIf { it.isNotBlank() && coords(it) == null }

    private fun geocode(query: String): Pair<Double, Double>? = runCatching {
        val u = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" + URLEncoder.encode(query, "UTF-8")
        val conn = (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", RouteManager.USER_AGENT)
        }
        val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
        conn.disconnect()
        if (arr.length() == 0) null
        else arr.getJSONObject(0).let { it.getString("lat").toDouble() to it.getString("lon").toDouble() }
    }.getOrNull()
}
