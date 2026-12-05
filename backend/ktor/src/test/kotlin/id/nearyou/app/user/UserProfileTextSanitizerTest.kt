package id.nearyou.app.user

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** `profile-edit` D2 — server-authoritative field sanitizing (pure, no DB). */
class UserProfileTextSanitizerTest : StringSpec({
    "display name: each run of control characters becomes one space" {
        sanitizeDisplayName("Raka\nPratama") shouldBe "Raka Pratama"
        sanitizeDisplayName("Raka\r\n\t Pratama") shouldBe "Raka  Pratama"
        sanitizeDisplayName("a\u0000b\u007Fc") shouldBe "a b c"
        sanitizeDisplayName("Raka Pratama") shouldBe "Raka Pratama"
    }

    "bio: CRLF and CR become LF" {
        sanitizeBio("a\r\nb\rc") shouldBe "a\nb\nc"
    }

    "bio: other control characters are removed, line breaks kept" {
        sanitizeBio("baris1\nbaris2\u0007\t") shouldBe "baris1\nbaris2"
        sanitizeBio("x\u0000y") shouldBe "xy"
    }

    "bio: runs of three or more newlines collapse to two" {
        sanitizeBio("a\n\n\n\nb") shouldBe "a\n\nb"
        sanitizeBio("a\r\n\r\n\r\nb") shouldBe "a\n\nb"
        sanitizeBio("a\n\nb") shouldBe "a\n\nb"
    }

    "display name: format characters are removed (ZWJ kept) and U+2028 / U+2029 become a space" {
        sanitizeDisplayName("an\u200Bjing") shouldBe "anjing"
        sanitizeDisplayName("Raka\u202E") shouldBe "Raka"
        sanitizeDisplayName("\uFEFFRaka\u00AD") shouldBe "Raka"
        sanitizeDisplayName("Raka\u2028\u2029Pratama") shouldBe "Raka Pratama"
        sanitizeDisplayName("👩\u200D💻") shouldBe "👩\u200D💻"
    }

    "bio: format characters are removed (ZWJ kept) and U+2028 / U+2029 count as line breaks" {
        sanitizeBio("a\u200Bb\u2066c") shouldBe "abc"
        sanitizeBio("a\u2028b") shouldBe "a\nb"
        sanitizeBio("a\u2029\u2029\u2029\u2029b") shouldBe "a\n\nb"
        sanitizeBio("👩\u200D💻") shouldBe "👩\u200D💻"
    }

    "bio: spaces and invisibles between line breaks cannot dodge the blank-line collapse" {
        sanitizeBio("a\n \n \n \nb") shouldBe "a\n\nb"
        sanitizeBio("a\n\u3000\n\u00A0\n\u200D\nb") shouldBe "a\n\nb"
        sanitizeBio("baris1   \nbaris2") shouldBe "baris1\nbaris2"
        sanitizeBio("a\n  b") shouldBe "a\n  b"
    }

    "visible text drops every default-ignorable code point (ZWJ, CGJ, variation selectors, fillers, tags)" {
        visibleText("ka\u200Dsar") shouldBe "kasar"
        visibleText("ka\u034F\uFE0F\u180Bsar") shouldBe "kasar"
        visibleText("\u3164\uFFA0\u115F") shouldBe ""
        visibleText("a\uDB40\uDC20b") shouldBe "ab"
        visibleText("👩\u200D💻 Raka") shouldBe "👩💻 Raka"
    }
})
