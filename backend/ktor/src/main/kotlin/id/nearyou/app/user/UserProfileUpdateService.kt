package id.nearyou.app.user

import id.nearyou.app.core.domain.moderation.INVISIBLE_CHAR_CLASS
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.guard.ContentEmptyException
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.moderation.TextModerator
import id.nearyou.app.moderation.Verdict
import id.nearyou.app.post.ContentModeratedProfanityException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Self-profile text write (`profile-edit`): sanitize → length-guard → reserved name → keyword-moderate → write.
 *
 * - Sanitizing is server-authoritative ([sanitizeDisplayName] / [sanitizeBio]); the client only
 *   mirrors the count for its counter.
 * - Length goes through the shared [ContentLengthGuard] (`user.display_name` = 50,
 *   `user.bio` = 160): NUL removal + NFKC + trim + visibility + code points, `content_empty` /
 *   `content_too_long` envelopes.
 * - Visibility: the guard treats a field with no visible character (only whitespace, U+2800 or
 *   default-ignorable code points such as ZWJ, variation selectors or Hangul fillers) as empty whatever
 *   its length, so such a display name is `content_empty` and such a bio is stored as `NULL`, never rejected.
 * - A display name on the [ReservedDisplayNames] list is [Result.NameReserved], unless it is the caller's stored
 *   name: a user who already has such a name can still change the bio. The stored name is read only after a match.
 * - Moderation runs once over both fields, BEFORE any connection is opened (docs/11 §3.2). ZWJ is kept
 *   in the stored text for emoji sequences; the matcher sees through it and every other invisible
 *   character (`KeywordMatcher` matches in `normalizeForMatch` form, so "ka\u200Dsar" is checked as "kasar"). A
 *   profanity `Reject` AND a UU ITE `Flag` both reject the whole save: a profile field has no
 *   hidden/queued state, so a soft-flagged bio would publish while waiting for review (the
 *   username precedent, docs/06 § Profile text moderation). Nothing is written and no
 *   `moderation_queue` row is created; no Layer 3.
 * - Failed saves are capped at [failedSaveCap] per [failedSaveWindow] (sliding). A slot is taken before
 *   sanitizing and handed back on success — and on a server fault in the read or the write — so only the caller's
 *   failures count. Without it, a reject that names
 *   neither the list nor the word would still be an unlimited, silent oracle for rebuilding the hidden
 *   keyword lists (posts soft-flag UU ITE hits silently; usernames cap failures the same way).
 */
class UserProfileUpdateService(
    private val repository: UserProfileUpdateRepository,
    private val contentGuard: ContentLengthGuard,
    private val textModerator: TextModerator,
    private val rateLimiter: RateLimiter,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val failedSaveCap: Int = DEFAULT_FAILED_SAVE_CAP,
    private val failedSaveWindow: Duration = DEFAULT_FAILED_SAVE_WINDOW,
) {
    sealed interface Result {
        data class Saved(val displayName: String, val bio: String?) : Result

        data class RateLimited(val retryAfterSeconds: Long) : Result

        /** The new display name imitates the brand, our staff or the deleted-account label; nothing was written. */
        data object NameReserved : Result

        /** The row was tombstoned between auth and the write — the same terminal state auth answers next. */
        data object AccountGone : Result
    }

    /** Validation and moderation failures are thrown (StatusPages envelopes); the slot they took stays spent. */
    suspend fun update(
        userId: UUID,
        rawDisplayName: String,
        rawBio: String?,
    ): Result {
        val key = failedSaveKey(userId)
        when (val rl = withContext(dbDispatcher) { rateLimiter.tryAcquire(userId, key, failedSaveCap, failedSaveWindow) }) {
            is RateLimiter.Outcome.RateLimited -> return Result.RateLimited(rl.retryAfterSeconds)
            is RateLimiter.Outcome.Allowed -> Unit
        }

        val displayName = contentGuard.enforce(DISPLAY_NAME_KEY, sanitizeDisplayName(rawDisplayName))
        val bio =
            rawBio?.let {
                try {
                    contentGuard.enforce(BIO_KEY, sanitizeBio(it))
                } catch (_: ContentEmptyException) {
                    null
                }
            }

        if (ReservedDisplayNames.isReserved(displayName) &&
            handingSlotBackOnFault(userId, key) { repository.storedDisplayName(userId) } != displayName
        ) {
            return Result.NameReserved
        }

        // Moderator does Redis / Remote-Config I/O on a cold cache → bounded dispatcher.
        val text = if (bio == null) displayName else "$displayName\n$bio"
        when (val verdict = withContext(dbDispatcher) { textModerator.moderate(text) }) {
            is Verdict.Reject -> throw ContentModeratedProfanityException(verdict.matchedKeywords)
            is Verdict.Flag -> throw ContentModeratedProfanityException(verdict.matchedKeywords)
            Verdict.Allow -> Unit
        }

        val written = handingSlotBackOnFault(userId, key) { repository.updateProfileText(userId, displayName, bio) }
        if (!written) return Result.AccountGone
        withContext(dbDispatcher) { rateLimiter.releaseMostRecent(userId, key) }
        return Result.Saved(displayName, bio)
    }

    /** A server fault is not the caller's failed attempt: hand the slot back, then 500. */
    private suspend fun <T> handingSlotBackOnFault(
        userId: UUID,
        key: String,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(dbDispatcher) { rateLimiter.releaseMostRecent(userId, key) }
            throw e
        }

    companion object {
        const val DISPLAY_NAME_KEY = "user.display_name"
        const val BIO_KEY = "user.bio"
        const val DEFAULT_FAILED_SAVE_CAP: Int = 10
        val DEFAULT_FAILED_SAVE_WINDOW: Duration = Duration.ofHours(1)

        /** Hourly sliding bucket (no `_day}` marker): `{scope:rate_profile_edit_fail}:{user:<uuid>}`. */
        fun failedSaveKey(userId: UUID): String = "{scope:rate_profile_edit_fail}:{user:$userId}"
    }
}

// Invisible format characters (zero-width space, bidi overrides, BOM, soft hyphen, …) except ZWJ, which
// emoji sequences need. They would hide keywords from the matcher, reorder the admin header around the
// name, or make a blank name look non-empty.
private val FORMAT_EXCEPT_ZWJ = Regex("[\\p{Cf}&&[^\\u200D]]")
private val LINE_BREAK_RUN = Regex("[\\p{Cc}\\u2028\\u2029]+")
private val CONTROL_EXCEPT_NEWLINE = Regex("[\\p{Cc}&&[^\\n]]")
private val UNICODE_LINE_BREAK = Regex("[\\u2028\\u2029]")
private val NEWLINE_RUN = Regex("\n{3,}")

// Spaces and invisible characters right before a line break: without this, "a\n \n \n \nb" would never
// form the 3-LF run that [NEWLINE_RUN] collapses. Blanks inside a line are kept.
private val BLANK_BEFORE_NEWLINE = Regex("[\\p{Zs}$INVISIBLE_CHAR_CLASS]+(?=\n)")

/** Single-line: format characters removed, then every run of control / Unicode line-break characters
 *  (incl. `\n`, `\r`, `\t`, U+2028, U+2029) becomes one space. */
internal fun sanitizeDisplayName(raw: String): String = raw.replace(FORMAT_EXCEPT_ZWJ, "").replace(LINE_BREAK_RUN, " ")

/** Keeps line breaks: CRLF / CR / U+2028 / U+2029 → LF, other control and format characters removed,
 *  spaces / invisibles before a LF dropped, 3+ LFs collapse to 2. */
internal fun sanitizeBio(raw: String): String =
    raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(UNICODE_LINE_BREAK, "\n")
        .replace(CONTROL_EXCEPT_NEWLINE, "")
        .replace(FORMAT_EXCEPT_ZWJ, "")
        .replace(BLANK_BEFORE_NEWLINE, "")
        .replace(NEWLINE_RUN, "\n\n")
