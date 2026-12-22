package id.nearyou.app.data.profile

/**
 * The self-profile text write consumed by `EditProfileViewModel`. Production binding:
 * [ProfileEditRepository]; commonTest substitutes a fake to drive each outcome.
 */
interface ProfileEditFlow {
    /** Issues `PATCH /api/v1/user/profile`; a blank [bio] is sent as null (clears it). */
    suspend fun save(
        displayName: String,
        bio: String,
    ): ProfileEditOutcome
}

/** Every save maps to exactly one member, keyed on the HTTP status (+ the error code for a 400). */
sealed interface ProfileEditOutcome {
    /** `200` — the stored (server-normalized) values. */
    data class Saved(val displayName: String, val bio: String?) : ProfileEditOutcome

    /** `400 content_moderated_profanity` — a keyword-moderation hit; nothing was written. */
    data object Moderated : ProfileEditOutcome

    /** `400 display_name_reserved` — the name imitates the brand, our staff or the deleted-account label. */
    data object NameReserved : ProfileEditOutcome

    /** Any other `400` (`content_empty` / `content_too_long` / `invalid_request`) or `413`. */
    data object Invalid : ProfileEditOutcome

    /** `429` — too many failed saves in the last hour; nothing was checked or written. */
    data object RateLimited : ProfileEditOutcome

    /** `5xx`, transport failure, an unparseable `200`, or any other status (incl. a terminal `401`,
     *  whose re-route the `Auth` plugin owns). */
    data object NetworkError : ProfileEditOutcome
}
