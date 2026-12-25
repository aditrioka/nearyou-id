package id.nearyou.app.screens.profileedit

import id.nearyou.app.screens.post.codePointLength

/** `users.display_name` limit (the backend `user.display_name` guard key), in Unicode code points. */
const val MAX_DISPLAY_NAME_CODE_POINTS: Int = 50

/** `users.bio` limit (the backend `user.bio` guard key), in Unicode code points. */
const val MAX_BIO_CODE_POINTS: Int = 160

/** The screen's top-level state: the on-entry self read, its failure (with retry), or the editor. */
enum class EditProfilePhase { Loading, LoadError, Editing }

/** One inline Bahasa message per failed save (the typed text is kept). */
enum class EditProfileError {
    /** `400 content_moderated_profanity` — a keyword-moderation hit. */
    MODERATED,

    /** `400 display_name_reserved` — the name imitates the brand, our staff or the deleted-account label. */
    NAME_RESERVED,

    /** Any other `400`, or `413` — e.g. the server's NFKC count went over the limit. */
    INVALID,

    /** `429` — the failed-save cap; retry later. */
    RATE_LIMITED,

    /** `5xx` / transport — retryable. */
    NETWORK,
}

/**
 * Pure, Compose-free projection of the Edit Profil screen (`profile-edit` D6). Counters count Unicode code
 * points of the trimmed text (an emoji counts 1). [saveEnabled] iff editing, the display name is non-blank and within limit, the
 * bio is within limit, at least one field differs from the loaded values once trimmed, no save is in flight, and none has
 * committed yet — so the client never sends a blank / over-limit / no-op / repeat save (the server re-guards
 * authoritatively).
 */
data class EditProfileUiState(
    val phase: EditProfilePhase,
    /** The handle — feeds the avatar tone only (the username is not editable here). */
    val username: String,
    val displayName: String,
    val bio: String,
    val displayNameCount: Int,
    val bioCount: Int,
    val displayNameOverLimit: Boolean,
    val bioOverLimit: Boolean,
    val saveEnabled: Boolean,
    /** A field differs from the loaded value once trimmed, and no save may have it already: leaving asks first. */
    val hasUnsavedChange: Boolean,
    val isSaving: Boolean,
    val error: EditProfileError?,
    /** One-shot: the save committed — the screen invokes `onSaved` (the host pops the route). */
    val saved: Boolean,
)

fun editProfileUiState(
    phase: EditProfilePhase,
    username: String,
    displayName: String,
    bio: String,
    loadedDisplayName: String,
    loadedBio: String,
    isSaving: Boolean,
    error: EditProfileError? = null,
    saved: Boolean = false,
): EditProfileUiState {
    // Counted on the trimmed text, which is what the server measures and stores: a trailing space on a
    // 50-code-point name must not disable "Simpan" for a save the server accepts.
    val nameCount = displayName.trim().codePointLength()
    val bioCount = bio.trim().codePointLength()
    val nameOver = nameCount > MAX_DISPLAY_NAME_CODE_POINTS
    val bioOver = bioCount > MAX_BIO_CODE_POINTS
    // The server trims both fields, so a whitespace-only edit at either end would be a no-op PATCH.
    val dirty = displayName.trim() != loadedDisplayName.trim() || bio.trim() != loadedBio.trim()
    return EditProfileUiState(
        phase = phase,
        username = username,
        displayName = displayName,
        bio = bio,
        displayNameCount = nameCount,
        bioCount = bioCount,
        displayNameOverLimit = nameOver,
        bioOverLimit = bioOver,
        saveEnabled =
            phase == EditProfilePhase.Editing &&
                displayName.isNotBlank() &&
                !nameOver &&
                !bioOver &&
                dirty &&
                !isSaving &&
                !saved,
        hasUnsavedChange = phase == EditProfilePhase.Editing && dirty && !isSaving && !saved,
        isSaving = isSaving,
        error = error,
        saved = saved,
    )
}
