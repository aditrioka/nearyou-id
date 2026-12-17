package id.nearyou.app.timeline

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/**
 * Pure unit coverage of the symmetric hide-distance rule (hide-distance capability) — no DB.
 * The end-to-end author/viewer/premium gating is covered by NearbyTimelineServiceTest (database).
 */
class EffectiveDistanceMetersTest : StringSpec({

    "both sides off → the shown distance in whole kilometres" {
        effectiveDistanceMeters(7400.0, authorHidesDistance = false, viewerHidesDistance = false) shouldBe 7000.0
        effectiveDistanceMeters(7600.0, authorHidesDistance = false, viewerHidesDistance = false) shouldBe 8000.0
    }

    "author hides → null (suppressed for every viewer)" {
        effectiveDistanceMeters(1234.5, authorHidesDistance = true, viewerHidesDistance = false).shouldBeNull()
    }

    "viewer hides → null (suppressed on every post)" {
        effectiveDistanceMeters(1234.5, authorHidesDistance = false, viewerHidesDistance = true).shouldBeNull()
    }

    "both hide → null" {
        effectiveDistanceMeters(1234.5, authorHidesDistance = true, viewerHidesDistance = true).shouldBeNull()
    }

    "a distance below the 5km floor becomes the floor" {
        effectiveDistanceMeters(15.0, authorHidesDistance = false, viewerHidesDistance = false) shouldBe 5000.0
    }
})
