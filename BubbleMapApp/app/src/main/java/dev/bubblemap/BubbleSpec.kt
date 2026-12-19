package dev.bubblemap

/**
 * What the OPPO Bubble (VBG01) expects, taken from the official app (com.oplus.ebadge 17.00.025,
 * BadgeScreenCastService / BadgeScreenVideoCodec / BadgeVideoBitrateController):
 * full-screen canvas 464x464, H.264 Baseline @ L3.1, 24 fps, 1 s GOP, no B-frames,
 * 300/400/500 kbps tiers, and no single NAL larger than 122 880 bytes.
 */
object BubbleSpec {
    const val SIZE = 464
    const val FPS = 24
    const val BITRATE = 400_000
    const val IFRAME_INTERVAL_S = 1
    const val NAL_LIMIT = 122_880

    /** Density of the virtual display the map is drawn on. Higher = bigger labels on the 1.73" panel. */
    const val MAP_DPI = 280

    val STYLES = linkedMapOf(
        "dark" to "https://tiles.openfreemap.org/styles/dark",
        "liberty" to "https://tiles.openfreemap.org/styles/liberty",
        "bright" to "https://tiles.openfreemap.org/styles/bright",
        "positron" to "https://tiles.openfreemap.org/styles/positron",
        "fiord" to "https://tiles.openfreemap.org/styles/fiord",
    )
}
