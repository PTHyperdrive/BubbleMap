package dev.bubblemap.render

import android.content.Context
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface

/** Crop of the mirrored screen, all in 0..1 of the screen: centre height and square side (fraction of width). */
object MirrorCrop {
    @Volatile var centerY = 0.62f
    @Volatile var side = 0.85f

    /**
     * Crop for a source of [w] x [h] pixels, normalized (left, top, width, height). The visible part is a
     * square [side] wide; when the output is taller than wide (OPPO's renderer input is screen-shaped)
     * the crop grows vertically around it so nothing gets stretched.
     */
    fun rect(w: Int, h: Int, outW: Int = 1, outH: Int = 1): RectF {
        val cw = side.coerceIn(0.2f, 1f)
        val ch = (cw * w / h * outH / outW).coerceAtMost(1f)
        val left = (1f - cw) / 2f
        val top = (centerY - ch / 2f).coerceIn(0f, 1f - ch)
        return RectF(left, top, left + cw, top + ch)
    }
}

/**
 * Mirrors the phone screen (e.g. Google Maps in navigation) through MediaProjection, then GL-crops a square
 * around the follow point. Needs the phone screen on with Maps in front - that's the trade-off vs MapFrameSource.
 */
class MirrorFrameSource(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val onStopped: () -> Unit,
) : FrameSource {

    private var renderer: GlCropRenderer? = null
    private var display: VirtualDisplay? = null
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            onStopped()
        }
    }

    override fun start(target: Surface, width: Int, height: Int) {
        val (inW, inH, dpi) = captureSize(ctx)
        val r = GlCropRenderer(target, width, height, inW, inH) { MirrorCrop.rect(inW, inH, width, height) }
        val input = r.start()
        renderer = r
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        display = projection.createVirtualDisplay(
            "BubbleMirror", inW, inH, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null,
        )
    }

    companion object {
        /** Screen capture size (short side 720) and matching density. */
        @Suppress("DEPRECATION")
        fun captureSize(ctx: Context): Triple<Int, Int, Int> {
            val metrics = DisplayMetrics()
            ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
            val scale = (720f / minOf(metrics.widthPixels, metrics.heightPixels)).coerceAtMost(1f)
            val w = (metrics.widthPixels * scale).toInt() and 1.inv()
            val h = (metrics.heightPixels * scale).toInt() and 1.inv()
            return Triple(w, h, (metrics.densityDpi * scale).toInt())
        }
    }

    override fun stop() {
        display?.release()
        display = null
        runCatching { projection.unregisterCallback(callback) }
        renderer?.release()
        renderer = null
    }

    val frames: Long get() = renderer?.frames ?: 0
}
