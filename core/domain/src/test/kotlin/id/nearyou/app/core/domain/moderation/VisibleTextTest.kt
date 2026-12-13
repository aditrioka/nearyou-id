package id.nearyou.app.core.domain.moderation

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class VisibleTextTest : StringSpec({
    "drops every format character (ZWSP, ZWNJ, ZWJ, BOM, soft hyphen, bidi, Arabic number sign)" {
        visibleText("a\u200Bb\u200Cc\u200Dd\uFEFFe\u00ADf\u202Eg\u2066h\u0600i") shouldBe "abcdefghi"
    }

    "drops every other default-ignorable code point (CGJ, variation selectors, fillers, tags)" {
        visibleText("ka\u034F\uFE0F\u180Bsar") shouldBe "kasar"
        visibleText("\u3164\uFFA0\u115F") shouldBe ""
        visibleText("a\uDB40\uDC20b") shouldBe "ab"
    }

    "keeps visible text, whitespace and the emoji a ZWJ joins" {
        visibleText("\uD83D\uDC69\u200D\uD83D\uDCBB Raka") shouldBe "\uD83D\uDC69\uD83D\uDCBB Raka"
        visibleText("halo D\u00FCnia, apa kabar?\n") shouldBe "halo D\u00FCnia, apa kabar?\n"
    }
})
