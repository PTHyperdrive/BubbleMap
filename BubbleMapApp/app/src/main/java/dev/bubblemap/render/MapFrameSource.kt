package dev.bubblemap.render

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.bubblemap.BubbleSpec
import dev.bubblemap.R
import dev.bubblemap.nav.NavInfo
import dev.bubblemap.nav.NavState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import dev.bubblemap.route.RouteManager
import dev.bubblemap.route.RouteState
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Our own Android Auto-style map: MapLibre + OpenFreeMap vector tiles on a private virtual display whose
 * buffer is the target Surface, so it renders with the phone screen off. Heading-up follow camera from raw
 * GPS (no Play services), Google Maps turn banner on top.
 */
class MapFrameSource(
    private val ctx: Context,
    private val styleUrl: String,
    private val dpi: Int = BubbleSpec.MAP_DPI,
    private val onTargetLost: (() -> Unit)? = null,
) : FrameSource, LocationListener {

    private var display: VirtualDisplay? = null
    private var presentation: MapPresentation? = null
    private var locationManager: LocationManager? = null
    private var repeater: GlCropRenderer? = null

    var lastFix: Location? = null
        private set

    /** Output frames / map frames actually rendered, for the status line. */
    val stats: String get() = repeater?.let { "out ${it.frames}f  map ${it.inputFrames}f" } ?: ""

    override fun start(target: Surface, width: Int, height: Int) {
        // The map renders into a repeater, which feeds [target] at a steady 24 fps: the map only draws when
        // something moves, but the Bubble pipeline stalls without a continuous feed.
        val r = GlCropRenderer(target, width, height, width, height, BubbleSpec.FPS, onTargetLost) { GlCropRenderer.FULL }
        val input = r.start()
        repeater = r
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val vd = dm.createVirtualDisplay(
            "BubbleMap", width, height, dpi, input,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        display = vd
        presentation = MapPresentation(ctx, vd.display, styleUrl).also { it.show() }
        startLocation()
    }

    override fun stop() {
        locationManager?.removeUpdates(this)
        locationManager = null
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        display?.release()
        display = null
        repeater?.release()
        repeater = null
    }

    @SuppressLint("MissingPermission") // caller checks ACCESS_FINE_LOCATION before starting
    private fun startLocation() {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        val last = listOf(LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
        last?.let { onLocationChanged(it) }
        // Fused (on Google phones this is Play services' fusion of GPS + Wi-Fi + motion sensors, the same
        // source Google Maps uses) works indoors and in tunnels where raw GPS has no fix.
        if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
            runCatching {
                val req = LocationRequest.Builder(500L).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
                lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, ctx.mainExecutor, this)
            }
        }
        runCatching {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
        }
        runCatching {
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 0f, this, Looper.getMainLooper())
        }
    }

    override fun onLocationChanged(location: Location) {
        // Prefer fused/GPS; ignore coarse network fixes while better ones are flowing.
        val prev = lastFix
        if (location.provider == LocationManager.NETWORK_PROVIDER && prev != null &&
            prev.provider != LocationManager.NETWORK_PROVIDER && location.time - prev.time < 10_000
        ) return
        lastFix = location
        RouteManager.onFix(ctx, location)
        presentation?.follow(location)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit

    private class MapPresentation(outer: Context, display: Display, private val styleUrl: String) :
        Presentation(outer, display) {

        private lateinit var mapView: MapView
        private lateinit var banner: View
        private lateinit var maneuver: ImageView
        private lateinit var distance: TextView
        private lateinit var street: TextView
        private lateinit var speed: TextView
        private var map: MapLibreMap? = null
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        private var side = BubbleSpec.SIZE
        private var frameH = BubbleSpec.SIZE
        private var safeTop = 0
        private var bearing = 0.0
        private var zoom = 16.5
        private var lastMoveAt = 0L
        private var pending: Location? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            MapLibre.getInstance(context)
            setContentView(R.layout.presentation_map)
            mapView = findViewById(R.id.map)
            banner = findViewById(R.id.banner)
            maneuver = findViewById(R.id.maneuver)
            distance = findViewById(R.id.distance)
            street = findViewById(R.id.street)
            speed = findViewById(R.id.speed)
            // The round panel shows a centred square of our frame (the frame itself may be screen-shaped
            // when it comes from OPPO's renderer). Overlays live in that square; the follow point sits at
            // 65 % of it (camera top padding 0.3 x side) so there's more road ahead than behind.
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
            side = minOf(dm.widthPixels, dm.heightPixels).takeIf { it > 0 } ?: BubbleSpec.SIZE
            frameH = dm.heightPixels.takeIf { it > 0 } ?: side
            // OPPO's renderer (fullscreen, contentFit=fill-circle) shows a circle `side` wide, centred in the
            // frame. (With a camera open it would shift up 0.15 x (H - side); the patched app keeps it centred
            // while we draw - BubbleHook.viewfinder.) Square frames (preview/record): top 0.
            safeTop = ((frameH - side) * VISIBLE_TOP).toInt().coerceAtLeast(0)
            findViewById<View>(R.id.safe).layoutParams =
                FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = safeTop }
            findViewById<View>(R.id.puck).translationY = ((FOLLOW_AT - 0.5) * side).toFloat()

            mapView.onCreate(savedInstanceState)
            mapView.getMapAsync { m ->
                map = m
                m.uiSettings.apply {
                    isCompassEnabled = false
                    isLogoEnabled = false
                    isAttributionEnabled = false
                    setAllGesturesEnabled(false)
                }
                m.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
                    if (styleUrl.endsWith("/dark") || styleUrl.endsWith("/fiord")) boostContrast(style)
                    addRouteLayers(style)
                }
                val start = pending
                val target = if (start != null) LatLng(start.latitude, start.longitude) else DEFAULT_TARGET
                m.moveCamera(CameraUpdateFactory.newCameraPosition(camera(target)))
            }
            mapView.onStart()
            mapView.onResume()

            scope.launch { NavState.info.collect { showNav(it) } }
            scope.launch { RouteState.route.collect { renderRoute() } }
            scope.launch { RouteState.destination.collect { renderDestination() } }
        }

        private var routeSource: GeoJsonSource? = null
        private var destSource: GeoJsonSource? = null
        private var here: LatLng? = null

        /** Blue route line (Google-ish) under the labels, plus a destination dot. */
        private fun addRouteLayers(style: Style) {
            val route = GeoJsonSource(ROUTE_SRC)
            val dest = GeoJsonSource(DEST_SRC)
            style.addSource(route)
            style.addSource(dest)
            routeSource = route
            destSource = dest
            val casing = LineLayer("bm-route-casing", ROUTE_SRC).withProperties(
                PropertyFactory.lineColor("#0B3D91"), PropertyFactory.lineWidth(11f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            val line = LineLayer("bm-route", ROUTE_SRC).withProperties(
                PropertyFactory.lineColor("#4C8DFF"), PropertyFactory.lineWidth(7f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            val dot = CircleLayer("bm-dest", DEST_SRC).withProperties(
                PropertyFactory.circleColor("#FF3B30"), PropertyFactory.circleRadius(7f),
                PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(2.5f),
            )
            // Above roads and 3D buildings (so the line never hides behind an extrusion), below the labels.
            val layers = style.layers
            val lastBuilding = layers.indexOfLast { it is FillExtrusionLayer }
            val firstLabel = layers.withIndex().firstOrNull { (i, l) -> i > lastBuilding && l is SymbolLayer }?.value?.id
            if (firstLabel != null) style.addLayerBelow(casing, firstLabel) else style.addLayer(casing)
            style.addLayerAbove(line, "bm-route-casing")
            style.addLayer(dot)
            renderRoute()
            renderDestination()
        }

        /** Only the road ahead: from the rider's current position along the remaining vertices. */
        private fun renderRoute() {
            val src = routeSource ?: return
            val r = RouteState.route.value
            if (r == null || r.size < 2) {
                src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
                return
            }
            val start = (RouteState.progressIndex + 1).coerceIn(1, r.size - 1)
            val pts = ArrayList<Point>(r.size - start + 1)
            here?.let { h ->
                if (RouteManager.distanceM(h.latitude, h.longitude, r.lats[start], r.lngs[start]) < 150) {
                    pts += Point.fromLngLat(h.longitude, h.latitude)
                }
            }
            for (i in start until r.size) pts += Point.fromLngLat(r.lngs[i], r.lats[i])
            if (pts.size >= 2) src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(pts)))
        }

        private fun renderDestination() {
            val src = destSource ?: return
            val d = RouteState.destination.value
            if (d == null) src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
            else src.setGeoJson(Feature.fromGeometry(Point.fromLngLat(d.lng, d.lat)))
        }

        override fun dismiss() {
            scope.cancel()
            runCatching {
                mapView.onPause()
                mapView.onStop()
                mapView.onDestroy()
            }
            super.dismiss()
        }

        fun follow(loc: Location) {
            pending = loc
            val m = map ?: return
            val mps = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
            if (loc.hasBearing() && mps >= 1.5) bearing = loc.bearing.toDouble()
            val wantZoom = when {
                mps < 4.0 -> 17.3   // < ~15 km/h
                mps < 11.0 -> 16.6  // < ~40 km/h
                mps < 19.5 -> 15.9  // < ~70 km/h
                else -> 15.2
            }
            zoom += (wantZoom - zoom) * 0.35
            val now = SystemClock.uptimeMillis()
            val update = CameraUpdateFactory.newCameraPosition(camera(LatLng(loc.latitude, loc.longitude)))
            // MapLibre rejects a 0 ms ease ("Null duration passed into easeCamera"): jump on the first fix.
            if (lastMoveAt == 0L) m.moveCamera(update)
            else m.easeCamera(update, (now - lastMoveAt).coerceIn(200, 1000).toInt())
            lastMoveAt = now

            speedKmh = if (mps >= 1.0) (mps * 3.6).toInt() else null
            updatePill()
            here = LatLng(loc.latitude, loc.longitude)
            renderRoute()
        }

        private var speedKmh: Int? = null
        private var remaining: Int? = null

        /** Bottom pill: current speed and, while navigating, route distance left. */
        private fun updatePill() {
            val left = remaining ?: RouteState.remainingM?.toInt()
            val parts = listOfNotNull(
                speedKmh?.let { "$it km/h" },
                left?.let { if (it >= 1000) "%.1f km".format(it / 1000.0) else "$it m" },
            )
            speed.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
            speed.text = parts.joinToString(" · ")
        }

        /** Follow point at FOLLOW_AT of the visible circle (above the Bubble's own shutter/menu buttons). */
        private fun camera(target: LatLng): CameraPosition {
            val targetY = safeTop + FOLLOW_AT * side
            val padTop = (2 * targetY - frameH).coerceAtLeast(0.0)
            val padBottom = (frameH - 2 * targetY).coerceAtLeast(0.0)
            return CameraPosition.Builder()
                .target(target)
                .zoom(zoom)
                .bearing(bearing)
                .tilt(45.0)
                .padding(0.0, padTop, 0.0, padBottom)
                .build()
        }

        /** Dark styles are tuned for big screens; on a 1.73" panel in daylight roads must pop. */
        private fun boostContrast(style: Style) {
            val major = Regex("motorway|trunk|primary|secondary|major")
            val road = Regex("highway|road|street|transportation|bridge|tunnel|minor|service|path")
            for (layer in style.layers) {
                val id = layer.id.lowercase()
                when (layer) {
                    is LineLayer -> if (road.containsMatchIn(id) && !id.contains("casing")) {
                        val color = if (major.containsMatchIn(id)) "#C9D3DD" else "#7C8894"
                        layer.setProperties(PropertyFactory.lineColor(color))
                    }
                    is SymbolLayer -> layer.setProperties(
                        PropertyFactory.textColor("#F2F5F8"),
                        PropertyFactory.textHaloColor("#000000"),
                        PropertyFactory.textHaloWidth(1.6f),
                    )
                }
            }
        }

        private fun showNav(info: NavInfo?) {
            remaining = info?.remainingMeters
            updatePill()
            if (info == null || (info.distance.isNullOrBlank() && info.instruction.isNullOrBlank())) {
                banner.visibility = View.GONE
                return
            }
            banner.visibility = View.VISIBLE
            maneuver.setImageBitmap(info.maneuver)
            if (!info.distance.isNullOrBlank()) {
                distance.visibility = View.VISIBLE
                distance.text = info.distance
                street.textSize = 10f
                street.maxLines = 1
            } else {
                // Live Update without a distance yet: the instruction becomes the main line.
                distance.visibility = View.GONE
                street.textSize = 12f
                street.maxLines = 2
            }
            street.text = info.instruction ?: ""
        }

        companion object {
            const val ROUTE_SRC = "bm-route-src"
            const val DEST_SRC = "bm-dest-src"
            /** Rider position, as a fraction of the visible circle's height (the Bubble's buttons sit at ~70-90 %). */
            const val FOLLOW_AT = 0.58

            /** Top of OPPO's visible circle as a fraction of (frame height - circle size): centred. */
            const val VISIBLE_TOP = 0.5
            val DEFAULT_TARGET = LatLng(10.7769, 106.7009)
        }
    }
}
