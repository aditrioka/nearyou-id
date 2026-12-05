package id.nearyou.app.user

import kotlinx.serialization.Serializable

/**
 * Request body for `PATCH /api/v1/user/profile` (the `profile-edit` capability).
 *
 * camelCase like the profile read wire. [displayName] is non-nullable, so a missing key, a JSON
 * `null`, or a non-string value fails deserialization → `400 invalid_request`. [bio] absent or
 * `null` decodes as `null` and clears the stored bio. Unknown keys (e.g. a smuggled `userId`) are
 * ignored by the app-wide `Json { ignoreUnknownKeys = true }`: the row is always the JWT `sub`.
 */
@Serializable
data class UserProfileUpdateRequest(
    val displayName: String,
    val bio: String? = null,
)

/**
 * `200` body — the stored (sanitized + NFKC-normalized) values. [bio] is omitted when `NULL`
 * (app-wide `explicitNulls = false`).
 */
@Serializable
data class UserProfileUpdateResponse(
    val displayName: String,
    val bio: String? = null,
)
