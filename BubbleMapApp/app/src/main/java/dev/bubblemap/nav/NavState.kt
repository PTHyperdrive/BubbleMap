package dev.bubblemap.nav

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One turn-by-turn step as Google Maps shows it in its navigation notification. */
data class NavInfo(
    val distance: String?,      // distance to the next manoeuvre ("200 m"), when Maps provides it
    val instruction: String?,   // "Turn left onto Lê Lợi"
    val eta: String?,           // "Arrive 9:27 PM"
    val remainingMeters: Int?,  // route length left (Live Update progress), if known
    val maneuver: Bitmap?,      // the turn arrow, recoloured white
    val updatedAt: Long,
)

object NavState {
    private val _info = MutableStateFlow<NavInfo?>(null)
    val info: StateFlow<NavInfo?> = _info
    fun update(info: NavInfo?) {
        _info.value = info
    }
}
