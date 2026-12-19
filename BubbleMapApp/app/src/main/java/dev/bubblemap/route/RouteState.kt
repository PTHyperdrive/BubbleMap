package dev.bubblemap.route

import kotlinx.coroutines.flow.MutableStateFlow

data class Destination(val name: String, val lat: Double, val lng: Double)

/** A route polyline with cumulative distances (metres) for progress / remaining-distance maths. */
class Route(
    val lats: DoubleArray,
    val lngs: DoubleArray,
    val cum: DoubleArray,
    val timeS: Double,
    val dest: Destination,
) {
    val lengthM: Double get() = if (cum.isEmpty()) 0.0 else cum.last()
    val size: Int get() = lats.size
}

object RouteState {
    val destination = MutableStateFlow<Destination?>(null)
    val route = MutableStateFlow<Route?>(null)
    val status = MutableStateFlow("no route - share a place from Google Maps to BubbleMap")

    /** Index of the route vertex just behind the rider. */
    @Volatile var progressIndex = 0

    /** Route distance left, from our own route (used when Google's notification gives none). */
    @Volatile var remainingM: Double? = null
}
