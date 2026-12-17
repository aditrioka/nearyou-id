package id.nearyou.distance

import kotlin.test.Test
import kotlin.test.assertEquals

/** [DistanceRenderer.roundMeters] on every target: the server sends its result, the app renders it. */
class DistanceRoundingTest {
    @Test
    fun roundsToWholeKilometresWithAFiveKilometreFloor() {
        val expected =
            listOf(
                0.0 to 5000.0,
                1234.5 to 5000.0,
                4999.9 to 5000.0,
                5000.0 to 5000.0,
                7400.0 to 7000.0,
                7500.0 to 8000.0,
                7600.0 to 8000.0,
                100_000.0 to 100_000.0,
            )
        expected.forEach { (raw, shown) -> assertEquals(shown, DistanceRenderer.roundMeters(raw), "raw=$raw") }
    }

    @Test
    fun aRoundedDistanceRendersTheSameTextAsTheRawOne() {
        // Half-metre steps from 0 to 100 km, so every point where the rounding flips is included.
        for (halfMeters in 0..200_000) {
            val raw = halfMeters / 2.0
            val rounded = DistanceRenderer.roundMeters(raw)
            assertEquals(DistanceRenderer.render(raw), DistanceRenderer.render(rounded), "raw=$raw")
            assertEquals(rounded, DistanceRenderer.roundMeters(rounded), "raw=$raw")
        }
    }
}
