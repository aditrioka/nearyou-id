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
})
