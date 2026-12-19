package dev.bubblemap.render

import android.view.Surface

/** Draws Bubble frames into any Surface: the on-phone preview, our H.264 encoder, or (later) the Bubble link. */
interface FrameSource {
    fun start(target: Surface, width: Int, height: Int)
    fun stop()
}
