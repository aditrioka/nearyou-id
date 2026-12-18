package id.nearyou.distance

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The one rule for a distance a user may see — **input is a fuzzed distance** already computed
 * against `display_location`, NOT the true distance. Nothing here fuzzes; it only applies the
 * display floor + rounding rules from `docs/05-Implementation.md § Distance Floor + Rounding`.
 */
object DistanceRenderer {
    /**
     * The shown distance in meters: whole kilometres, never below 5 km. The server sends this value, so
     * a response carries nothing finer than the card shows. Rounding twice changes nothing.
     */
    fun roundMeters(distanceMeters: Double): Double = (max(distanceMeters, 5000.0) / 1000.0).roundToInt() * 1000.0

    /** The same distance as text: `4500.0` → `"5km"`, `7600.0` → `"8km"`. */
    fun render(distanceMeters: Double): String = "${(roundMeters(distanceMeters) / 1000.0).roundToInt()}km"
}
