package dev.bubblemap

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import dev.bubblemap.nav.NavState
import dev.bubblemap.render.MirrorCrop
import dev.bubblemap.route.Destination
import dev.bubblemap.route.RouteManager
import dev.bubblemap.route.RouteState
import dev.bubblemap.route.ShareParser
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private var service: StreamService? = null
    private var previewSurface: Surface? = null
    private var pendingWithConsent: ((Pair<Int, Intent>) -> Unit)? = null
    private val ui = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()

    private lateinit var statusChip: Chip
    private lateinit var bubbleDetail: TextView
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var routeTitle: TextView
    private lateinit var routeStatus: TextView
    private lateinit var turnsStatus: TextView
    private lateinit var turnsLast: TextView
    private lateinit var btnNotifAccess: MaterialButton
    private lateinit var btnBgLocation: MaterialButton
    private lateinit var status: TextView

    /** Debug hooks: adb shell am start -n dev.bubblemap/.MainActivity --es auto <action> */
    private var autoAction: String? = null

    /** Screenshot mode for the docs (--ez demo true): sample turn text, no diagnostics, no real data. */
    private var demo = false
    private var demoTicks = 0

    /** Debug hooks (auto actions, demo mode) only exist in debuggable builds. */
    private val debuggable by lazy { applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as StreamService.LocalBinder).service
            service = s
            // Auto-arm: stay ready in the foreground so the map takes over as soon as the OPPO preview starts.
            if (Prefs.autoArm(this@MainActivity) && s.armed == null && !s.bubbleLive && hasLocation()) s.arm(mode())
            runAuto()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val action = pendingWithConsent
        pendingWithConsent = null
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) action?.invoke(r.resultCode to data)
        else toast(getString(R.string.toast_no_capture))
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusChip = findViewById(R.id.status_chip)
        bubbleDetail = findViewById(R.id.bubble_detail)
        modeGroup = findViewById(R.id.mode_group)
        routeTitle = findViewById(R.id.route_title)
        routeStatus = findViewById(R.id.route_status)
        turnsStatus = findViewById(R.id.turns_status)
        turnsLast = findViewById(R.id.turns_last)
        btnNotifAccess = findViewById(R.id.btn_notif_access)
        btnBgLocation = findViewById(R.id.btn_bg_location)
        status = findViewById(R.id.status)
        autoAction = if (debuggable) intent.getStringExtra("auto") else null
        demo = debuggable && intent.getBooleanExtra("demo", false)
        Prefs.loadCrop(this)
        RouteManager.init(this)
        startService(Intent(this, StreamService::class.java))

        setupBubbleCard()
        setupRouteCard()
        setupStyleCard()
        setupMirrorCard()
        setupPreviewCard()
        btnNotifAccess.setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        findViewById<MaterialButton>(R.id.btn_patch).setOnClickListener {
            startActivity(Intent(this, dev.bubblemap.patcher.PatchActivity::class.java))
        }

        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        permissions.launch(wanted.toTypedArray())
        handleIncoming(intent)
    }

    // ---- Bubble card ------------------------------------------------------------------------------------------

    private fun setupBubbleCard() {
        modeGroup.check(if (Prefs.mode(this) == StreamService.Mode.MIRROR) R.id.mode_mirror else R.id.mode_map)
        modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val m = if (id == R.id.mode_mirror) StreamService.Mode.MIRROR else StreamService.Mode.MAP
            Prefs.setMode(this, m)
            findViewById<MaterialCardView>(R.id.card_mirror).visibility =
                if (m == StreamService.Mode.MIRROR) View.VISIBLE else View.GONE
        }
        findViewById<MaterialCardView>(R.id.card_mirror).visibility =
            if (Prefs.mode(this) == StreamService.Mode.MIRROR) View.VISIBLE else View.GONE

        findViewById<MaterialButton>(R.id.btn_send).setOnClickListener { sendToBubble() }
        findViewById<MaterialSwitch>(R.id.sw_auto).apply {
            isChecked = Prefs.autoArm(this@MainActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setAutoArm(this@MainActivity, on)
                if (on && hasLocation()) service?.let { if (it.armed == null) it.arm(mode()) }
            }
        }
        btnBgLocation.setOnClickListener {
            // Android 11+ only grants "all the time" from the settings page this opens.
            permissions.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        }
        findViewById<MaterialButton>(R.id.btn_stop).setOnClickListener { service?.stopAll() }
    }

    /** Arm, then jump to the OPPO Bubble app, where the live preview is started. */
    private fun sendToBubble() {
        if (!hasLocation()) {
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
            toast(getString(R.string.toast_allow_location))
            return
        }
        service?.arm(mode())
        val launch = packageManager.getLaunchIntentForPackage(OPPO_PACKAGE)
        if (launch == null) {
            toast(getString(R.string.toast_no_oppo))
            return
        }
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---- Route card -------------------------------------------------------------------------------------------

    private fun setupRouteCard() {
        findViewById<MaterialButton>(R.id.btn_route_clear).setOnClickListener { RouteManager.clear(this) }
        findViewById<MaterialSwitch>(R.id.sw_google_nav).apply {
            isChecked = Prefs.googleNav(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Prefs.setGoogleNav(this@MainActivity, on) }
        }
    }

    /** Google Maps → Share → BubbleMap (text with a maps link), or a geo: link. */
    private fun handleIncoming(intent: Intent) {
        when {
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true -> {
                val text = listOfNotNull(
                    intent.getStringExtra(Intent.EXTRA_SUBJECT),
                    intent.getStringExtra(Intent.EXTRA_TEXT),
                ).joinToString("\n")
                if (text.isBlank()) return
                toast(getString(R.string.toast_finding))
                background.execute {
                    val d = runCatching { ShareParser.resolve(text) }.getOrNull()
                    runOnUiThread { if (d != null) routeTo(d, startGoogle = true) else toast(getString(R.string.toast_no_coords)) }
                }
                intent.action = null
            }
            intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "geo" -> {
                ShareParser.fromGeoUri(intent.data!!)?.let { routeTo(it, startGoogle = true) } ?: toast(getString(R.string.toast_bad_geo))
                intent.action = null
            }
            debuggable && intent.getStringExtra("auto") == "route_clear" -> RouteManager.clear(this)
            debuggable && intent.getStringExtra("auto") == "route_to" -> {
                val lat = intent.getDoubleExtra("lat", Double.NaN)
                val lng = intent.getDoubleExtra("lng", Double.NaN)
                if (!lat.isNaN() && !lng.isNaN()) {
                    routeTo(Destination(intent.getStringExtra("name") ?: "Test", lat, lng), startGoogle = false)
                }
            }
        }
    }

    private fun routeTo(d: Destination, startGoogle: Boolean) {
        RouteManager.setDestination(this, d)
        toast(getString(R.string.toast_route_to, d.name))
        if (startGoogle && Prefs.googleNav(this)) {
            val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${d.lat},${d.lng}&mode=l"))
                .setPackage("com.google.android.apps.maps")
            runCatching { startActivity(nav) }.onFailure { toast(getString(R.string.toast_no_gmaps)) }
        }
    }

    // ---- Style / mirror / preview -----------------------------------------------------------------------------

    private fun setupStyleCard() {
        val group = findViewById<ChipGroup>(R.id.style_group)
        val current = Prefs.styleKey(this)
        for (key in BubbleSpec.STYLES.keys) {
            val chip = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = key.replaceFirstChar { it.uppercase() }
                isCheckable = true
                isChecked = key == current
                setOnCheckedChangeListener { _, checked -> if (checked) Prefs.setStyle(this@MainActivity, key) }
            }
            group.addView(chip)
        }
    }

    private fun setupMirrorCard() {
        findViewById<Slider>(R.id.crop_y).apply {
            value = ((MirrorCrop.centerY - 0.2f) / 0.7f * 100).coerceIn(0f, 100f)
            addOnChangeListener { _, v, _ -> MirrorCrop.centerY = 0.2f + v / 100f * 0.7f }
            addOnSliderTouchListener(saveCropOnRelease)
        }
        findViewById<Slider>(R.id.crop_zoom).apply {
            value = ((1f - MirrorCrop.side) / 0.65f * 100).coerceIn(0f, 100f)
            addOnChangeListener { _, v, _ -> MirrorCrop.side = 1f - v / 100f * 0.65f }
            addOnSliderTouchListener(saveCropOnRelease)
        }
    }

    private val saveCropOnRelease = object : Slider.OnSliderTouchListener {
        override fun onStartTrackingTouch(slider: Slider) = Unit
        override fun onStopTrackingTouch(slider: Slider) = Prefs.saveCrop(this@MainActivity)
    }

    private fun setupPreviewCard() {
        val preview = findViewById<TextureView>(R.id.preview)
        preview.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        preview.clipToOutline = true
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                st.setDefaultBufferSize(BubbleSpec.SIZE, BubbleSpec.SIZE)
                previewSurface = Surface(st)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                service?.stopPreview()
                previewSurface?.release()
                previewSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        findViewById<MaterialButton>(R.id.btn_preview).setOnClickListener {
            val s = previewSurface ?: return@setOnClickListener toast(getString(R.string.toast_preview_not_ready))
            val m = mode()
            withSourceReady(m) { c -> service?.startPreview(m, s, c) }
        }
        findViewById<MaterialButton>(R.id.btn_record).setOnClickListener {
            val m = mode()
            withSourceReady(m) { c -> service?.startRecord(m, 15, c) }
        }
    }

    // ---- lifecycle / status ------------------------------------------------------------------------------------

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
        autoAction = if (debuggable) intent.getStringExtra("auto") else null
        if (debuggable && intent.hasExtra("demo")) demo = intent.getBooleanExtra("demo", false)
        runAuto()
    }

    private fun runAuto() {
        val a = autoAction ?: return
        if (a == "route_to" || a == "route_clear") {
            autoAction = null
            return
        }
        val s = service ?: return
        when (a) {
            "record_map" -> s.startRecord(StreamService.Mode.MAP, intent.getIntExtra("secs", 15), null)
            "preview_map" -> previewSurface?.let { s.startPreview(StreamService.Mode.MAP, it, null) } ?: return
            "arm_map" -> s.arm(StreamService.Mode.MAP)
            "arm_mirror" -> s.arm(StreamService.Mode.MIRROR)
            "stop" -> s.stopAll()
        }
        autoAction = null
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, StreamService::class.java), connection, BIND_AUTO_CREATE)
        ui.post(refresh)
    }

    override fun onStop() {
        ui.removeCallbacks(refresh)
        unbindService(connection)
        service = null
        super.onStop()
    }

    private val refresh = object : Runnable {
        override fun run() {
            val s = service
            when {
                s?.bubbleLive == true -> statusChip.setText(R.string.status_live)
                s?.armed != null -> statusChip.setText(R.string.status_armed)
                else -> statusChip.setText(R.string.status_idle)
            }
            bubbleDetail.text = s?.state ?: ""
            if (demoTicks == 0 || !demo) {
                val st = dev.bubblemap.patcher.PatchKey.targetState(this@MainActivity)
                findViewById<TextView>(R.id.oppo_state).setText(
                    when (st) {
                        dev.bubblemap.patcher.PatchKey.TargetState.NOT_INSTALLED -> R.string.oppo_not_installed
                        dev.bubblemap.patcher.PatchKey.TargetState.ORIGINAL -> R.string.oppo_original
                        dev.bubblemap.patcher.PatchKey.TargetState.PATCHED -> R.string.oppo_patched
                    }
                )
                findViewById<MaterialButton>(R.id.btn_patch).visibility =
                    if (st == dev.bubblemap.patcher.PatchKey.TargetState.PATCHED) View.GONE else View.VISIBLE
            }

            val dest = RouteState.destination.value
            routeTitle.text = dest?.name ?: getString(R.string.no_destination)
            routeStatus.text = RouteState.status.value

            val access = NotificationManagerCompat.getEnabledListenerPackages(this@MainActivity).contains(packageName)
            btnNotifAccess.visibility = if (access) View.GONE else View.VISIBLE
            turnsStatus.setText(if (access) R.string.turns_on else R.string.turns_off)
            val nav = NavState.info.value
            turnsLast.text = nav?.let { listOfNotNull(it.distance, it.instruction).joinToString(" · ") } ?: ""
            turnsLast.visibility = if (nav == null) View.GONE else View.VISIBLE

            val bgOk = Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(
                this@MainActivity, Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            btnBgLocation.visibility = if (Prefs.autoArm(this@MainActivity) && !bgOk) View.VISIBLE else View.GONE

            status.text = s?.details()?.trim().orEmpty()
            if (demo) {
                turnsLast.setText(R.string.demo_turn)
                turnsLast.visibility = View.VISIBLE
                status.text = ""
                if (++demoTicks > 4) return // freeze so screenshot / uiautomator tooling sees an idle UI
            }
            ui.postDelayed(this, 500)
        }
    }

    private fun mode() =
        if (modeGroup.checkedButtonId == R.id.mode_mirror) StreamService.Mode.MIRROR else StreamService.Mode.MAP

    /** Map needs location permission; mirror needs a fresh screen-capture consent each run. */
    private fun withSourceReady(mode: StreamService.Mode, action: (Pair<Int, Intent>?) -> Unit) {
        when (mode) {
            StreamService.Mode.MAP -> {
                if (!hasLocation()) {
                    permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                    toast(getString(R.string.toast_allow_location))
                    return
                }
                action(null)
            }
            StreamService.Mode.MIRROR -> {
                pendingWithConsent = { c -> action(c) }
                consent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
            }
        }
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val OPPO_PACKAGE = "com.oplus.ebadge"
    }
}
