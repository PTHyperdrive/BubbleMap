package dev.bubblemap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import dev.bubblemap.encode.BubbleEncoder
import dev.bubblemap.encode.H264FileSink
import dev.bubblemap.link.LinkResult
import dev.bubblemap.render.FrameSource
import dev.bubblemap.render.GlCropRenderer
import dev.bubblemap.render.MapFrameSource
import dev.bubblemap.render.MirrorCrop
import dev.bubblemap.render.MirrorFrameSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Owns the running frame source (and encoder when recording). Foreground so the map keeps rendering
 * with the screen off; type location for the map, mediaProjection for the mirror.
 */
class StreamService : Service() {

    enum class Mode { MAP, MIRROR }

    inner class LocalBinder : Binder() {
        val service: StreamService get() = this@StreamService
    }

    private val binder = LocalBinder()
    private val main = Handler(Looper.getMainLooper())
    private var source: FrameSource? = null
    private var encoder: BubbleEncoder? = null
    private var projection: MediaProjection? = null
    private var stopTask: Runnable? = null

    @Volatile var state: String = ""
        private set

    /** Set while waiting for / serving the patched OPPO Bubble app. */
    @Volatile var armed: Mode? = null
        private set

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        stopAll()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * Stay in the foreground and wait for the OPPO Bubble app to start its live preview. If an OPPO preview is
     * still open from before (its surface is remembered), the map resumes on it right away.
     */
    fun arm(mode: Mode) {
        stopAll()
        // From the background (auto-arm when OPPO starts a preview) Android may refuse a foreground start;
        // the map still draws (we're bound by OPPO's foreground service), location then needs "Allow all the time".
        runCatching { goForeground(Mode.MAP, "Waiting for the Bubble preview") }
            .onFailure { android.util.Log.w("BubbleMap", "arm without foreground service: $it") }
        Prefs.setMode(this, mode)
        armed = mode
        state = getString(R.string.state_armed, modeName(mode))
        val t = bubbleTarget
        if (t != null && mode == Mode.MAP && t.surface.isValid) {
            runCatching { attachBubble(t.surface, t.width, t.height, t.dpi) }
                .onSuccess { state = getString(R.string.state_resumed) }
                .onFailure { bubbleTarget = null }
        }
    }

    /** True while frames are going to the Bubble. */
    val bubbleLive: Boolean get() = armed != null && bubbleTarget != null && source != null

    private class BubbleTarget(val surface: Surface, val width: Int, val height: Int, val dpi: Int)

    /** OPPO's preview surface, kept until it's gone so a re-arm can resume on an open preview. */
    private var bubbleTarget: BubbleTarget? = null

    /** Called (main thread) when the patched OPPO app starts a preview and offers its renderer surface. */
    fun attachBubble(surface: Surface, width: Int, height: Int, dpi: Int): LinkResult {
        if (armed == null && Prefs.autoArm(this)) {
            armed = Prefs.mode(this).also {
                runCatching { goForeground(Mode.MAP, "Drawing on the Bubble") }
                    .onFailure { e -> android.util.Log.w("BubbleMap", "auto-arm without foreground service: $e") }
            }
        }
        val mode = armed ?: return LinkResult.Stock
        source?.let { runCatching { it.stop() } }
        source = null
        bubbleTarget = BubbleTarget(surface, width, height, dpi)
        val lost: () -> Unit = {
            main.post {
                bubbleTarget = null
                if (armed != null) detachBubble()
            }
        }
        val result = when (mode) {
            Mode.MAP -> {
                val src = MapFrameSource(this, Prefs.styleUrl(this), onTargetLost = lost)
                src.start(surface, width, height)
                source = src
                state = getString(R.string.state_live, modeName(Mode.MAP))
                LinkResult.Drawn
            }
            Mode.MIRROR -> {
                val (inW, inH, inDpi) = MirrorFrameSource.captureSize(this)
                val renderer = GlCropRenderer(surface, width, height, inW, inH, BubbleSpec.FPS, lost) {
                    MirrorCrop.rect(inW, inH, width, height)
                }
                val input = renderer.start()
                source = RendererSource(renderer)
                state = getString(R.string.state_live, modeName(Mode.MIRROR))
                LinkResult.Mirror(input, inW, inH, inDpi)
            }
        }
        // Keep the CPU running with the screen off / phone in a pocket while frames go to the Bubble.
        if (wakeLock?.isHeld != true) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BubbleMap:stream")
                .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }
        return result
    }

    fun detachBubble() {
        source?.let { runCatching { it.stop() } }
        source = null
        releaseWakeLock()
        armed?.let { state = getString(R.string.state_stopped, modeName(it)) }
    }

    /** The phone-preview TextureView went away: stop only if that preview is what's running. */
    fun stopPreview() {
        if (previewing) stopAll()
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var previewing = false

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private class RendererSource(val renderer: GlCropRenderer) : FrameSource {
        override fun start(target: Surface, width: Int, height: Int) = Unit
        override fun stop() = renderer.release()
    }

    fun startPreview(mode: Mode, surface: Surface, consent: Pair<Int, Intent>?) {
        if (bubbleLive) {
            state = "streaming to the Bubble - Preview would stop it (tap Stop first)"
            return
        }
        stopAll()
        goForeground(mode, "Preview")
        val src = makeSource(mode, consent) ?: return
        runCatching { src.start(surface, BubbleSpec.SIZE, BubbleSpec.SIZE) }
            .onFailure { fail("preview failed", it); return }
        source = src
        previewing = true
        state = "preview · ${mode.name.lowercase()}"
    }

    fun startRecord(mode: Mode, seconds: Int, consent: Pair<Int, Intent>?) {
        if (bubbleLive) {
            state = "streaming to the Bubble - Record would stop it (tap Stop first)"
            return
        }
        stopAll()
        goForeground(mode, "Recording test clip")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(getExternalFilesDir(null), "bubble_${mode.name.lowercase()}_$stamp.h264")
        val enc = BubbleEncoder(H264FileSink(file))
        runCatching { enc.start() }.onFailure { fail("encoder failed", it); return }
        val src = makeSource(mode, consent) ?: run { enc.stop(); return }
        runCatching { src.start(enc.inputSurface, BubbleSpec.SIZE, BubbleSpec.SIZE) }
            .onFailure { enc.stop(); fail("source failed", it); return }
        source = src
        encoder = enc
        state = "recording ${seconds}s · ${mode.name.lowercase()}"
        val task = Runnable {
            val summary = enc.summary()
            stopAll()
            state = "saved ${file.absolutePath}\n$summary"
        }
        stopTask = task
        main.postDelayed(task, seconds * 1000L)
    }

    private fun modeName(m: Mode) =
        getString(if (m == Mode.MAP) R.string.mode_name_map else R.string.mode_name_mirror)

    fun stopAll() {
        armed = null
        previewing = false
        releaseWakeLock()
        stopTask?.let(main::removeCallbacks)
        stopTask = null
        source?.let { runCatching { it.stop() } }
        source = null
        encoder?.stop()
        encoder = null
        projection?.let { runCatching { it.stop() } }
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        state = getString(R.string.state_idle)
    }

    /** One-line live details for the UI. */
    fun details(): String {
        val sb = StringBuilder()
        encoder?.let { sb.append("enc: ").append(it.summary()).append('\n') }
        (source as? MapFrameSource)?.stats?.takeIf { it.isNotEmpty() }?.let { sb.append(it).append('\n') }
        (source as? MapFrameSource)?.lastFix?.let {
            sb.append("fix: %.5f, %.5f  ±%.0f m  %s".format(Locale.US, it.latitude, it.longitude, it.accuracy, it.provider))
                .append('\n')
        }
        (source as? MirrorFrameSource)?.let { sb.append("mirror frames: ").append(it.frames).append('\n') }
        (source as? RendererSource)?.let { sb.append("mirror frames: ").append(it.renderer.frames).append('\n') }
        return sb.toString()
    }

    private fun makeSource(mode: Mode, consent: Pair<Int, Intent>?): FrameSource? = when (mode) {
        Mode.MAP -> MapFrameSource(this, Prefs.styleUrl(this))
        Mode.MIRROR -> {
            if (consent == null) {
                state = "screen capture not allowed"
                null
            } else {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val p = mpm.getMediaProjection(consent.first, consent.second)
                if (p == null) {
                    state = "screen capture unavailable"
                    null
                } else {
                    projection = p
                    MirrorFrameSource(this, p) {
                        main.post {
                            projection = null
                            stopAll()
                            state = "screen capture ended"
                        }
                    }
                }
            }
        }
    }

    private fun goForeground(mode: Mode, what: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("BubbleMap · ${mode.name.lowercase()}")
            .setContentText(what)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        val type = if (mode == Mode.MAP) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        startForeground(NOTIF_ID, n, type)
    }

    private fun fail(what: String, t: Throwable) {
        android.util.Log.e("BubbleMap", what, t)
        stopAll()
        state = "$what: ${t.javaClass.simpleName}: ${t.message}"
    }

    companion object {
        private const val CHANNEL = "stream"
        private const val NOTIF_ID = 1

        @Volatile var instance: StreamService? = null
            private set
    }
}
