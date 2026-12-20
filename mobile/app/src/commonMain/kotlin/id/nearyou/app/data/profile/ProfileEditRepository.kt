package id.nearyou.app.data.profile

/** Maps each [ProfileEditApiResult] to exactly one [ProfileEditOutcome] (`profile-edit` D5). */
class ProfileEditRepository(
    private val apiClient: ProfileEditApiClient,
    // Diagnostic sink (status / type only — never the typed text). No-op default for tests.
    private val diagnosticLog: (String) -> Unit = {},
) : ProfileEditFlow {
    override suspend fun save(
        displayName: String,
        bio: String,
    ): ProfileEditOutcome =
        when (val result = apiClient.save(displayName, bio.takeUnless { it.isBlank() })) {
            is ProfileEditApiResult.Success -> ProfileEditOutcome.Saved(result.body.displayName, result.body.bio)
            is ProfileEditApiResult.NetworkError -> {
                diagnosticLog("profile_edit_network_error: ${result.cause::class.simpleName}")
                ProfileEditOutcome.NetworkError
            }
            is ProfileEditApiResult.HttpError ->
                when {
                    result.status == 400 && result.errorCode == MODERATED_CODE -> ProfileEditOutcome.Moderated
                    result.status == 400 && result.errorCode == NAME_RESERVED_CODE -> ProfileEditOutcome.NameReserved
                    result.status == 400 || result.status == 413 -> ProfileEditOutcome.Invalid
                    result.status == 429 -> ProfileEditOutcome.RateLimited
                    else -> {
                        diagnosticLog("profile_edit_http_error: status=${result.status}")
                        ProfileEditOutcome.NetworkError
                    }
                }
        }

    private companion object {
        const val MODERATED_CODE = "content_moderated_profanity"
        const val NAME_RESERVED_CODE = "display_name_reserved"
    }
}
