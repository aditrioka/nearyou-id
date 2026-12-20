package id.nearyou.app.post

import id.nearyou.app.infra.repo.PostsTimelineRepository
import id.nearyou.app.infra.repo.TimelineRow
import id.nearyou.app.timeline.NearbyTimelineService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.UUID

/** Exception text is recorded on spans, where location data is not allowed (`observability-otel-foundation`). No database. */
class LocationOutOfBoundsExceptionTest : StringSpec({

    val neverQueried =
        object : PostsTimelineRepository {
            override fun nearby(
                viewerId: UUID,
                viewerLat: Double,
                viewerLng: Double,
                radiusMeters: Int,
                cursorCreatedAt: Instant?,
                cursorPostId: UUID?,
                limit: Int,
            ): List<TimelineRow> = error("a position outside the envelope must not be queried")
        }

    "the exception text carries no coordinate" {
        val thrown =
            shouldThrow<LocationOutOfBoundsException> {
                NearbyTimelineService(neverQueried)
                    .nearby(UUID.randomUUID(), viewerLat = 6.504, viewerLng = 106.8, NearbyTimelineService.FREE_RADIUS_M, cursor = null)
            }
        // toString() is the class name and the message.
        thrown.toString().filter(Char::isDigit) shouldBe ""
    }
})
