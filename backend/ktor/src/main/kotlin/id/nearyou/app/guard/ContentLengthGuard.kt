package id.nearyou.app.guard

import id.nearyou.app.core.domain.moderation.visibleText
import io.ktor.server.application.Application
import org.slf4j.LoggerFactory
import java.text.Normalizer

/**
 * Central input length-guard registry. Routes that accept user-authored text call
 * [enforce] and receive a normalized string or throw a typed exception the
 * StatusPages handler maps to `content_empty` / `content_too_long` (both 400).
 *
 * Units are Unicode code points — NOT bytes, NOT Java chars. This matters for
 * emoji: a four-byte UTF-8 emoji counts as 1-2 code points (usually 1 for
 * non-SP-sequenced emoji, 2 for VS16 / ZWJ base + combiner).
 *
 * Input routes register their keys in `installContentLengthGuard()` (e.g.
 * `user.display_name` = 50 and `user.bio` = 160 for `profile-edit`). The
 * middleware itself doesn't need a change.
 */
class ContentLengthGuard(
    private val limits: Map<String, Int>,
) {
    /**
     * Drop U+0000 (Postgres `text` cannot store it), normalize (NFKC), trim, then
     * length-check. Returns the normalized string on success. Throws [ContentEmptyException]
     * for null input and for input with no visible character: empty, whitespace-only, or only
     * the format / default-ignorable characters [visibleText] removes (the one definition of
     * "invisible", shared with `KeywordMatcher`). The returned string keeps those characters
     * (ZWJ in emoji sequences). Throws [ContentTooLongException] for code-point count > the
     * registered limit; the empty check runs first, so input with no visible character is
     * empty whatever its length.
     */
    fun enforce(
        key: String,
        raw: String?,
    ): String {
        val limit = limits[key] ?: error("ContentLengthGuard: no limit registered for '$key'")
        val normalized = Normalizer.normalize((raw ?: "").replace("\u0000", ""), Normalizer.Form.NFKC).trim()
        if (visibleText(normalized).isBlank()) throw ContentEmptyException(key)
        val codePoints = normalized.codePointCount(0, normalized.length)
        if (codePoints > limit) throw ContentTooLongException(key, codePoints, limit)
        return normalized
    }

    fun limitFor(key: String): Int? = limits[key]
}

class ContentEmptyException(val key: String) :
    RuntimeException("content empty for key=$key")

class ContentTooLongException(
    val key: String,
    val actualCodePoints: Int,
    val limit: Int,
) : RuntimeException("content exceeds limit: key=$key, cp=$actualCodePoints, limit=$limit")

/**
 * Register the guard at startup. Routes inject the resulting [ContentLengthGuard]
 * via Koin. Each input-bearing feature change should update the map by adding its
 * own key-limit entry here — one place, easy to audit.
 */
fun Application.installContentLengthGuard(): ContentLengthGuard {
    val guard =
        ContentLengthGuard(
            limits =
                mapOf(
                    // docs/05-Implementation.md: post content 280 code points.
                    "post.content" to 280,
                    // Reply content: 280 code points (matches post length — docs/05-Implementation.md §733).
                    "reply.content" to 280,
                    // Chat content: 2000 code points per docs/02-Product.md:319.
                    "chat.content" to 2000,
                    // content-moderation-appeal: appeal free-text ≤1000 code points
                    // (the V34 appeals.appeal_text CHECK is the DB-level backstop).
                    "appeal.text" to 1000,
                    // profile-edit: PATCH /api/v1/user/profile (V2 VARCHAR(50) / VARCHAR(160)
                    // columns are the DB-level backstop).
                    "user.display_name" to 50,
                    "user.bio" to 160,
                ),
        )
    log.info("ContentLengthGuard installed with {} registered keys", guard.limitFor("post.content"))
    return guard
}

private val log = LoggerFactory.getLogger(ContentLengthGuard::class.java)
