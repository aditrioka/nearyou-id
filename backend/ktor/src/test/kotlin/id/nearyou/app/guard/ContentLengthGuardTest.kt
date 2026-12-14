package id.nearyou.app.guard

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.server.testing.testApplication

class ContentLengthGuardTest : StringSpec({
    val guard = ContentLengthGuard(mapOf("post.content" to 280))

    "accepts a normal 20-char post" {
        guard.enforce("post.content", "Halo dari Jakarta!!!") shouldBe "Halo dari Jakarta!!!"
    }

    "accepts exactly-280-code-point content" {
        val exactly280 = "a".repeat(280)
        guard.enforce("post.content", exactly280) shouldBe exactly280
    }

    "rejects 281 code points with ContentTooLong" {
        val overflow = "a".repeat(281)
        val ex = shouldThrow<ContentTooLongException> { guard.enforce("post.content", overflow) }
        ex.key shouldBe "post.content"
        ex.actualCodePoints shouldBe 281
        ex.limit shouldBe 280
    }

    "rejects empty with ContentEmpty" {
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", "") }
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", null) }
    }

    "rejects whitespace-only with ContentEmpty (post-trim)" {
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", "   ") }
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", "\t\n  ") }
    }

    "rejects content with no visible character with ContentEmpty (#686)" {
        // Format characters (ZWSP, word joiner, BOM, soft hyphen), other default-ignorable code points
        // (CGJ, VS16, Hangul filler), ZWJ, mixed with spaces: each displays as empty.
        listOf("\u200B", "\u200B\u2060\uFEFF", "\u200B \u3164\u200D", " \u00AD\u034F\uFE0F ").forEach {
            shouldThrow<ContentEmptyException> { guard.enforce("post.content", it) }
        }
    }

    "braille pattern blank U+2800 alone is empty; real braille text is visible (#691)" {
        for (blank in listOf("\u2800", "\u2800\u2800 \u2800", "\u200B\u2800")) {
            shouldThrow<ContentEmptyException> { guard.enforce("post.content", blank) }
        }
        guard.enforce("post.content", "\u2813\u280A") shouldBe "\u2813\u280A"
        guard.enforce("post.content", "halo\u2800") shouldBe "halo\u2800"
    }

    "content with no visible character is empty whatever its length (empty check runs first)" {
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", "\u3164".repeat(281)) }
    }

    "invisible characters next to visible text count toward the limit (the stored string is what is counted)" {
        shouldThrow<ContentTooLongException> { guard.enforce("post.content", "a" + "\u200B".repeat(280)) }
    }

    "keeps invisible characters next to visible text (the ZWJ of an emoji sequence survives)" {
        guard.enforce("post.content", "\uD83D\uDC69\u200D\uD83D\uDCBB") shouldBe "\uD83D\uDC69\u200D\uD83D\uDCBB"
        guard.enforce("post.content", "\u200Bhalo") shouldBe "\u200Bhalo"
    }

    "U+0000 is dropped from the stored string; NUL-only content is empty" {
        guard.enforce("post.content", "a\u0000b") shouldBe "ab"
        guard.enforce("post.content", "\u0000 halo \u0000") shouldBe "halo"
        // Removed before NFKC, so a NUL cannot block composition: e + NUL + combining acute is stored as é.
        guard.enforce("post.content", "e\u0000\u0301") shouldBe "\u00E9"
        shouldThrow<ContentEmptyException> { guard.enforce("post.content", "\u0000\u0000") }
    }

    "NFKC normalization: fullwidth digit ASCII-folds" {
        // fullwidth "１２３" (U+FF11..U+FF13) → "123" under NFKC
        guard.enforce("post.content", "１２３") shouldBe "123"
    }

    "counts Unicode code points, not Java chars" {
        // An emoji above BMP is 2 Java chars but 1 code point.
        // Rocket 🚀 = U+1F680 (surrogate pair, 2 chars, 1 code point).
        val oneCodePoint = "🚀"
        val accepted = guard.enforce("post.content", oneCodePoint)
        accepted.codePointCount(0, accepted.length) shouldBe 1
        // A string of 280 emoji should be accepted despite being 560 Java chars.
        val twoEightyEmoji = "🚀".repeat(280)
        twoEightyEmoji.length shouldBe 560 // Java-char count
        guard.enforce("post.content", twoEightyEmoji).codePointCount(0, 560) shouldBe 280
    }

    "281 emoji code points rejected" {
        val over = "🚀".repeat(281)
        shouldThrow<ContentTooLongException> { guard.enforce("post.content", over) }
    }

    "unknown key is a programmer error (not a runtime rejection)" {
        shouldThrow<IllegalStateException> { guard.enforce("bogus.key", "x") }
    }

    // The production registration (Application.installContentLengthGuard), not a hand-built map: a key typo
    // there would make enforce() throw IllegalStateException → every profile save a 500.
    "the production guard registers the profile-edit keys at 50 / 160 code points" {
        testApplication {
            application {
                val production = installContentLengthGuard()
                production.limitFor("user.display_name") shouldBe 50
                production.limitFor("user.bio") shouldBe 160
            }
            startApplication()
        }
    }
})
