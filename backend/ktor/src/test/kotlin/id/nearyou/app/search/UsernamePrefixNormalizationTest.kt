package id.nearyou.app.search

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The typeahead query guard (`SearchService.normalizeUsernamePrefix`, design D2); pure, no DB. */
class UsernamePrefixNormalizationTest : StringSpec({

    val normalize: (String) -> String? = { SearchService.normalizeUsernamePrefix(it) }

    "trims, drops one leading @ and lowercases" {
        normalize("  @Budi_S ") shouldBe "budi_s"
        normalize("rina.k") shouldBe "rina.k"
    }

    "full-width characters fold to ASCII under NFKC" {
        normalize("＠ｂｕｄｉ") shouldBe "budi"
    }

    "only ONE leading @ is dropped" {
        normalize("@@budi") shouldBe null
    }

    "length boundary is 2..60 after normalisation" {
        normalize("a") shouldBe null
        normalize("@a") shouldBe null
        normalize("ab") shouldBe "ab"
        normalize("a".repeat(60)) shouldBe "a".repeat(60)
        normalize("a".repeat(61)) shouldBe null
    }

    "non-username characters reject the whole query" {
        listOf("", "  ", "ab cd", "ab-cd", "ab☕", "ab%", "büdi").forEach { normalize(it) shouldBe null }
    }
})
