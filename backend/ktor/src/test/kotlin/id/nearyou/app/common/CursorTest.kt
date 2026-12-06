package id.nearyou.app.common

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** The shared keyset cursor: round-trip, and every malformed input maps to [InvalidCursorException] (→ 400). */
class CursorTest : StringSpec({
    fun raw(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    val id = UUID.fromString("00000000-0000-4000-8000-000000000001")

    "an encoded cursor decodes back to the same pair" {
        val cursor = Cursor(Instant.parse("2026-12-06T10:15:30.123456Z"), id)
        decodeCursor(encodeCursor(cursor)) shouldBe cursor
    }

    "bad base64, bad JSON, bad instant and bad uuid are invalid cursors" {
        for (encoded in listOf(
            "%%%",
            raw("not json"),
            raw("""{"c":"yesterday","i":"$id"}"""),
            raw("""{"c":"2026-01-01T00:00:00Z","i":"x"}"""),
        )) {
            shouldThrow<InvalidCursorException> { decodeCursor(encoded) }
        }
    }

    // A year Instant.parse accepts but Postgres timestamptz cannot store used to reach the query and 500.
    "an instant outside 1970..9999 is an invalid cursor, not a 500" {
        for (instant in listOf("+300000-01-01T00:00:00Z", "+10000-01-01T00:00:00Z", "1969-12-31T23:59:59Z")) {
            shouldThrow<InvalidCursorException> { decodeCursor(raw("""{"c":"$instant","i":"$id"}""")) }
        }
    }

    "the range bounds themselves are accepted" {
        decodeCursor(raw("""{"c":"1970-01-01T00:00:00Z","i":"$id"}""")).createdAt shouldBe Instant.EPOCH
        decodeCursor(raw("""{"c":"9999-12-31T23:59:59Z","i":"$id"}""")).createdAt shouldBe Instant.parse("9999-12-31T23:59:59Z")
    }
})
