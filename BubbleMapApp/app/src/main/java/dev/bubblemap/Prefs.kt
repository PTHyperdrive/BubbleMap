package dev.bubblemap

import android.content.Context
import dev.bubblemap.render.MirrorCrop
import dev.bubblemap.route.Destination

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("bubblemap", Context.MODE_PRIVATE)

    fun styleKey(ctx: Context): String = sp(ctx).getString("style", "dark") ?: "dark"
    fun styleUrl(ctx: Context): String = BubbleSpec.STYLES[styleKey(ctx)] ?: BubbleSpec.STYLES.values.first()
    fun setStyle(ctx: Context, key: String) = sp(ctx).edit().putString("style", key).apply()

    fun loadCrop(ctx: Context) {
        MirrorCrop.centerY = sp(ctx).getFloat("crop_y", MirrorCrop.centerY)
        MirrorCrop.side = sp(ctx).getFloat("crop_side", MirrorCrop.side)
    }

    fun saveDestination(ctx: Context, d: Destination) = sp(ctx).edit()
        .putString("dest_name", d.name)
        .putString("dest_lat", d.lat.toString())
        .putString("dest_lng", d.lng.toString())
        .apply()

    fun loadDestination(ctx: Context): Destination? {
        val s = sp(ctx)
        val lat = s.getString("dest_lat", null)?.toDoubleOrNull() ?: return null
        val lng = s.getString("dest_lng", null)?.toDoubleOrNull() ?: return null
        return Destination(s.getString("dest_name", null) ?: "Destination", lat, lng)
    }

    fun clearDestination(ctx: Context) =
        sp(ctx).edit().remove("dest_name").remove("dest_lat").remove("dest_lng").apply()

    /** Take over the Bubble preview automatically whenever the OPPO app starts one (no "Send to Bubble" needed). */
    fun autoArm(ctx: Context): Boolean = sp(ctx).getBoolean("auto_arm", true)
    fun setAutoArm(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("auto_arm", on).apply()

    /** Map or mirror, remembered for auto-arm. */
    fun mode(ctx: Context): StreamService.Mode =
        runCatching { StreamService.Mode.valueOf(sp(ctx).getString("mode", "MAP")!!) }.getOrDefault(StreamService.Mode.MAP)
    fun setMode(ctx: Context, m: StreamService.Mode) = sp(ctx).edit().putString("mode", m.name).apply()

    /** Also start Google Maps (two-wheeler) navigation to a shared destination, for voice + turn banner. */
    fun googleNav(ctx: Context): Boolean = sp(ctx).getBoolean("google_nav", true)
    fun setGoogleNav(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("google_nav", on).apply()

    fun saveCrop(ctx: Context) = sp(ctx).edit()
        .putFloat("crop_y", MirrorCrop.centerY)
        .putFloat("crop_side", MirrorCrop.side)
        .apply()
}
