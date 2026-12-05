package id.nearyou.app.user

import id.nearyou.app.guard.ContentEmptyException
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.moderation.TextModerator
import id.nearyou.app.moderation.Verdict
import id.nearyou.app.post.ContentModeratedProfanityException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Self-profile text write (`profile-edit`): sanitize → length-guard → keyword-moderate → write.
 *
 * - Sanitizing is server-authoritative ([sanitizeDisplayName] / [sanitizeBio]); the client only
 *   mirrors the count for its counter.
 * - Length goes through the shared [ContentLengthGuard] (`user.display_name` = 50,
 *   `user.bio` = 160): NFKC + trim + code points, `content_empty` / `content_too_long` envelopes.
 *   A bio that is blank after normalizing is stored as `NULL`, never rejected.
 * - Moderation runs once over both fields, BEFORE any connection is opened (docs/11 §3.2). A
 *   profanity `Reject` AND a UU ITE `Flag` both reject the whole save: a profile field has no
 *   hidden/queued state, so a soft-flagged bio would publish while waiting for review (the
 *   username precedent, docs/06 § Profile text moderation). Nothing is written and no
 *   `moderation_queue` row is created; no Layer 3.
 */
class UserProfileUpdateService(
    private val repository: UserProfileUpdateRepository,
    private val contentGuard: ContentLengthGuard,
    private val textModerator: TextModerator,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    data class Saved(val displayName: String, val bio: String?)

    suspend fun update(
        userId: UUID,
        rawDisplayName: String,
        rawBio: String?,
    ): Saved {
        val displayName = contentGuard.enforce(DISPLAY_NAME_KEY, sanitizeDisplayName(rawDisplayName))
        val bio =
            rawBio?.let {
                try {
                    contentGuard.enforce(BIO_KEY, sanitizeBio(it))
                } catch (_: ContentEmptyException) {
                    null
                }
            }

        // Moderator does Redis / Remote-Config I/O on a cold cache → bounded dispatcher.
        val text = if (bio == null) displayName else "$displayName\n$bio"
        when (val verdict = withContext(dbDispatcher) { textModerator.moderate(text) }) {
            is Verdict.Reject -> throw ContentModeratedProfanityException(verdict.matchedKeywords)
            is Verdict.Flag -> throw ContentModeratedProfanityException(verdict.matchedKeywords)
            Verdict.Allow -> Unit
        }

        repository.updateProfileText(userId, displayName, bio)
        return Saved(displayName, bio)
    }

    companion object {
        const val DISPLAY_NAME_KEY = "user.display_name"
        const val BIO_KEY = "user.bio"
    }
}

private val CONTROL_RUN = Regex("\\p{Cc}+")
private val CONTROL_EXCEPT_NEWLINE = Regex("[\\p{Cc}&&[^\\n]]")
private val NEWLINE_RUN = Regex("\n{3,}")

/** Single-line: every run of ISO control characters (incl. `\n`, `\r`, `\t`) becomes one space. */
internal fun sanitizeDisplayName(raw: String): String = raw.replace(CONTROL_RUN, " ")

/** Keeps line breaks: CRLF / CR → LF, other control characters removed, 3+ LFs collapse to 2. */
internal fun sanitizeBio(raw: String): String =
    raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(CONTROL_EXCEPT_NEWLINE, "")
        .replace(NEWLINE_RUN, "\n\n")
