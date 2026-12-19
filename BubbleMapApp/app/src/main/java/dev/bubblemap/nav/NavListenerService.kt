package dev.bubblemap.nav

import android.app.Notification
import android.content.res.ColorStateList
import android.graphics.Color
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.graphics.drawable.toBitmap

/**
 * Reads Google Maps' ongoing navigation notification (needs the user to grant notification access once).
 * Two formats exist:
 *  - classic: title = distance ("200 m"), text = instruction, large icon = arrow;
 *  - Android 16 Live Update (ProgressStyle): title = instruction, shortCriticalText = distance (may be empty),
 *    subText = "Arrive 9:27 PM", progress/progressMax = metres driven / route length, arrow tinted black.
 */
class NavListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        runCatching { activeNotifications }.getOrNull()?.forEach { handle(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (isNavigation(sbn)) NavState.update(null)
    }

    private fun isNavigation(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName !in NAV_PACKAGES) return false
        val n = sbn.notification
        return n.category == Notification.CATEGORY_NAVIGATION ||
            (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
    }

    private fun handle(sbn: StatusBarNotification) {
        if (!isNavigation(sbn)) return
        val n = sbn.notification
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val critical = ex.getCharSequence(EXTRA_SHORT_CRITICAL_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val progress = ex.getInt(Notification.EXTRA_PROGRESS, -1)
        val max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, -1)

        val (distance, instruction) = if (title != null && DISTANCE.containsMatchIn(title)) {
            title to text // classic
        } else {
            critical to (title ?: text) // Live Update
        }
        val icon = runCatching {
            n.getLargeIcon()?.loadDrawable(this)?.mutate()?.apply {
                setTintList(ColorStateList.valueOf(Color.WHITE))
            }?.toBitmap(ICON_PX, ICON_PX)
        }.getOrNull()

        NavState.update(
            NavInfo(
                distance = distance,
                instruction = instruction,
                eta = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
                remainingMeters = if (max > 0 && progress in 0..max) max - progress else null,
                maneuver = icon,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    companion object {
        private const val ICON_PX = 128
        private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
        private val DISTANCE = Regex("""^\s*[\d.,]+\s*(m|km|ft|mi|yd)\b""", RegexOption.IGNORE_CASE)
        val NAV_PACKAGES = setOf("com.google.android.apps.maps")
    }
}
