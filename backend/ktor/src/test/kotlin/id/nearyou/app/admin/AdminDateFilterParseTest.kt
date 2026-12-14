package id.nearyou.app.admin

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

/**
 * Fast unit test (no DB) for [parseAdminDay], the one lenient `from` / `to` parser
 * every admin date filter shares. An extended ISO year (`+300000-01-01`) used to
 * parse and then overflow Postgres `timestamptz` (a 500), and `+999999999-12-31`
 * made the callers' `plusDays(1)` throw (`admin-username-history-filters` review).
 */
class AdminDateFilterParseTest : StringSpec({
    "a plain YYYY-MM-DD day parses" {
        parseAdminDay(" 2026-12-01 ") shouldBe LocalDate.of(2026, 12, 1)
    }

    "null, blank and malformed values are ignored" {
        listOf(null, "", "   ", "not-a-date", "2026-13-45", "2026-02-30", "01-12-2026").forEach {
            parseAdminDay(it) shouldBe null
        }
    }

    "extended and out-of-range years are ignored, never a 500" {
        listOf("+300000-01-01", "+999999999-12-31", "-5000-01-01", "0000-01-01", "+10000-01-01").forEach {
            parseAdminDay(it) shouldBe null
        }
    }

    "the year-range edges still parse and survive the callers' plusDays(1)" {
        parseAdminDay("0001-01-01") shouldBe LocalDate.of(1, 1, 1)
        parseAdminDay("9999-12-31")!!.plusDays(1) shouldBe LocalDate.of(10000, 1, 1)
    }
})
