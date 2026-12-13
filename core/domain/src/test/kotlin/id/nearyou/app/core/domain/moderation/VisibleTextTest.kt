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

    "drops non-whitespace control characters, keeps the whitespace ones" {
        visibleText("a\u0000b\u0008c\u001Bd\u007Fe\u0085f\u009Fg") shouldBe "abcdefg"
        visibleText("a\tb\nc\u000Bd\u000Ce\rf\u001Cg\u001Fh") shouldBe "a\tb\nc\u000Bd\u000Ce\rf\u001Cg\u001Fh"
    }

    "the ASCII fast path is safe: no printable-ASCII or whitespace-control char is in the class" {
        val invisible = Regex("[$INVISIBLE_CHAR_CLASS]")
        for (c in (' '..'~') + ('\t'..'\r')) {
            invisible.containsMatchIn(c.toString()) shouldBe false
        }
    }

    "the braille pattern blank U+2800 reads as a space; every other braille pattern stays (#691)" {
        visibleText("\u2800") shouldBe " "
        visibleText("ka\u2800sar") shouldBe "ka sar"
        visibleText("\u2801\u2813\u28FF") shouldBe "\u2801\u2813\u28FF"
    }

    "keeps visible text, whitespace and the emoji a ZWJ joins" {
        visibleText("\uD83D\uDC69\u200D\uD83D\uDCBB Raka") shouldBe "\uD83D\uDC69\uD83D\uDCBB Raka"
        visibleText("halo D\u00FCnia, apa kabar?\n") shouldBe "halo D\u00FCnia, apa kabar?\n"
    }
})
