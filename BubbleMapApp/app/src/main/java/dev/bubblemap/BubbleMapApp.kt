package dev.bubblemap

import android.app.Application
import com.google.android.material.color.DynamicColors

class BubbleMapApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this) // Material You colours on Android 12+
    }
}
