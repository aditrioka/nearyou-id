package id.nearyou.app.data.profile

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/**
 * `PATCH /api/v1/user/profile` body, mirroring the shipped `UserProfileUpdateRequest` — camelCase
 * `displayName` / `bio`. A null [bio] is omitted under the app-wide `explicitNulls = false`, which the
 * backend reads as "clear the bio".
 */
@Serializable
data class ProfileEditRequestDto(
    val displayName: String,
    val bio: String? = null,
)

/** `200` body — the stored values; `bio` absent when NULL. */
@Serializable
data class ProfileEditResponseDto(
    val displayName: String,
    val bio: String? = null,
)

/** The shared `{ "error": { "code" } }` StatusPages envelope. */
@Serializable
private data class ProfileEditErrorBody(val error: ProfileEditErrorDetail)

@Serializable
private data class ProfileEditErrorDetail(val code: String? = null)

/**
 * Low-level result: `200` → [Success]; any other status → [HttpError] (status + best-effort
 * `error.code`); transport failure or an unparseable `200` → [NetworkError]. A non-2xx is a value,
 * never a thrown exception.
 */
sealed interface ProfileEditApiResult {
    data class Success(val body: ProfileEditResponseDto) : ProfileEditApiResult

    data class HttpError(val status: Int, val errorCode: String?) : ProfileEditApiResult

    data class NetworkError(val cause: Throwable) : ProfileEditApiResult
}

/**
 * Thin wrapper over the shared [HttpClient] for the self-profile text write (`profile-edit`). The Bearer
 * header and the terminal-401 re-route belong to the shipped `Auth` plugin — this client MUST NOT
 * reimplement either. It MUST NOT log bodies (display name / bio are user-authored text).
 */
class ProfileEditApiClient(
    private val client: HttpClient,
) {
    suspend fun save(
        displayName: String,
        bio: String?,
    ): ProfileEditApiResult {
        val response: HttpResponse =
            try {
                client.patch("/api/v1/user/profile") {
                    contentType(ContentType.Application.Json)
                    setBody(ProfileEditRequestDto(displayName = displayName, bio = bio))
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                return ProfileEditApiResult.NetworkError(cause)
            }
        if (response.status == HttpStatusCode.OK) {
            return try {
                ProfileEditApiResult.Success(response.body<ProfileEditResponseDto>())
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                ProfileEditApiResult.NetworkError(cause)
            }
        }
        return ProfileEditApiResult.HttpError(status = response.status.value, errorCode = response.errorCode())
    }

    private suspend fun HttpResponse.errorCode(): String? =
        try {
            body<ProfileEditErrorBody>().error.code
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            null
        }
}
