package id.nearyou.app.auth

import id.nearyou.app.network.clearCachedBearerTokens
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

private const val ACCESS_TOKEN_TTL_SECONDS_DEFAULT = 900

/** `POST /api/v1/auth/signin` request body. `device_fingerprint_hash` is omitted (Decision 9). */
@Serializable
data class SignInRequest(
    val provider: String,
    @SerialName("id_token") val idToken: String,
)

/**
 * `POST /api/v1/auth/signup` request body (Mobile #4). Carries `{provider, id_token, date_of_birth}`
 * in snake_case per the `auth-signup` spec wire contract (pinned by the backend `AuthWireFormatTest`),
 * plus an OPTIONAL [inviteCode] (`invite_code`) when the user entered a referral code at signup
 * (mobile-referral). `device_fingerprint_hash` is omitted (design D4 — attestation deferred, consistent
 * with the sign-in DTO's Decision 9). `dateOfBirth` is an ISO-8601 `YYYY-MM-DD` string (the
 * `LocalDate.toString()` form). [inviteCode] defaults to `null`; with the client's `encodeDefaults =
 * false` / `explicitNulls = false` Json, a null value omits the `invite_code` key from the body
 * entirely (matching the backend's `inviteCode?.trim()?.takeIf { it.isNotEmpty() }` treatment).
 */
@Serializable
data class SignUpRequest(
    val provider: String,
    @SerialName("id_token") val idToken: String,
    @SerialName("date_of_birth") val dateOfBirth: String,
    @SerialName("invite_code") val inviteCode: String? = null,
)

/** `POST /api/v1/auth/refresh` request body. */
@Serializable
data class RefreshRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

/**
 * `POST /api/v1/auth/logout` request body (logout-revocation). [fcmToken] carries the device's
 * current FCM token so the backend deletes its `user_fcm_tokens` row (pushes stop on this device);
 * null omits the key (client Json `explicitNulls = false`) and the backend deletes nothing.
 */
@Serializable
data class LogoutRequest(
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("fcm_token") val fcmToken: String? = null,
)

/** Shared success body of `/signin`, `/refresh` and `/signup` per the auth-signin, auth-session and auth-signup specs. */
@Serializable
data class SignInResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Int = ACCESS_TOKEN_TTL_SECONDS_DEFAULT,
    // `/signup` only (mobile-onboarding). Optional: a decode failure on a 201 would read as a network error, and the
    // retry would then hit 409.
    val username: String? = null,
)

/** Backend error envelope: `{ "error": { "code": "user_not_found", ... } }`. */
@Serializable
data class BackendErrorBody(
    val error: ErrorEnvelope? = null,
    // content-moderation-appeal: the banned/suspended sign-in `403` carries the limited appeal token
    // alongside the error envelope (`auth-signin`). Null on every other error body.
    @SerialName("appeal_token") val appealToken: String? = null,
    // appeal-sign-in-ban-distinction: the `account_banned` `403` carries `suspended_until` (ISO-8601
    // expiry ⇒ suspension; `null` ⇒ permanent ban). Defaulted so an OLDER backend that omits the
    // field (or any non-banned error body) parses as `null` — the safe-degrade-to-permanent path.
    @SerialName("suspended_until") val suspendedUntil: String? = null,
)

@Serializable
data class ErrorEnvelope(
    val code: String,
)

/**
 * Low-level result of an auth token-exchange call (`/signin` AND `/signup` — both yield a token
 * pair on success, an HTTP status on rejection, or a transport failure). `AuthRepository` maps
 * this onto the user-facing `SignInOutcome` / `SignUpOutcome`, keying on [HttpError.status] so it
 * stays free of status-code arithmetic AND so the flat-vs-nested `/signup` error envelopes never
 * affect routing (design D2/D8 — [code] is informational only and is `null` for the flat `403`).
 */
sealed interface SignInApiResult {
    /** [username] is the new account's handle after a `/signup`; `null` otherwise, or when the body had none. */
    data class Success(val tokens: TokenPair, val username: String? = null) : SignInApiResult

    /** Non-2xx response. [code] is the backend error envelope's `error.code` when parseable
     *  (the flat `/signup` `403 user_blocked` body has no `code` → `null`; map on [status]).
     *  [appealToken] is the limited appeal token from the banned/suspended sign-in `403` body
     *  (content-moderation-appeal); null on every other non-2xx. [suspendedUntil] is the raw
     *  ISO-8601 `suspended_until` from the `account_banned` `403` (appeal-sign-in-ban-distinction):
     *  non-null ⇒ suspension, null ⇒ permanent ban (or an older backend that omits the field).
     *  [retryAfterSeconds] is the parsed `Retry-After` header on a `429`
     *  (auth-endpoint-rate-limits); null when absent / unparseable / not a `429`. */
    data class HttpError(
        val status: Int,
        val code: String?,
        val appealToken: String? = null,
        val suspendedUntil: String? = null,
        val retryAfterSeconds: Long? = null,
    ) : SignInApiResult

    /** Transport-level failure (IOException, timeout, host unreachable). */
    data class NetworkError(val cause: Throwable) : SignInApiResult
}

/**
 * Thin wrapper over the shared [HttpClient] for the unauthenticated `/signin` exchange.
 *
 * The `/signin` request body is exactly `{ "provider": "google", "id_token": <token> }` — no
 * `device_fingerprint_hash` (Decision 9). The canonical unified-provider endpoint
 * `/api/v1/auth/signin` is used (NOT a per-provider sub-path) per
 * `openspec/specs/mobile-auth-signin/spec.md` § "Sign-in API call uses canonical
 * unified-provider endpoint".
 */
class AuthApiClient(
    private val client: HttpClient,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /**
     * `POST /api/v1/auth/logout` (logout-revocation): server-side revoke of [refreshToken] plus
     * deletion of the device's `user_fcm_tokens` row when [fcmToken] is present. Bearer is attached
     * by the shared client's Auth plugin — call BEFORE wiping the token store. Best-effort by
     * contract (`mobile-settings` spec): returns true on 2xx; any transport failure or non-2xx
     * returns false and is never thrown (cancellation excepted), so the caller's local wipe always
     * proceeds.
     */
    suspend fun logout(
        refreshToken: String,
        fcmToken: String?,
    ): Boolean =
        try {
            val response =
                client.post("/api/v1/auth/logout") {
                    contentType(ContentType.Application.Json)
                    setBody(LogoutRequest(refreshToken = refreshToken, fcmToken = fcmToken))
                }
            response.status.isSuccess()
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            false
        }

    /**
     * Drops the shared client's cached bearer tokens so the next request re-runs `loadTokens` (reads the
     * store). Called when a new session's pair is persisted ([AuthRepository]) and after a proactive refresh
     * (`ProactiveTokenRefreshTrigger`).
     */
    fun clearCachedBearerTokens() = client.clearCachedBearerTokens()

    suspend fun signIn(idToken: String): SignInApiResult {
        val response: HttpResponse =
            try {
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = idToken))
                }
            } catch (cause: CancellationException) {
                // Never swallow cancellation — let structured concurrency unwind so the
                // caller (AuthRepository) can map it to SignInOutcome.Cancelled (§6).
                throw cause
            } catch (cause: Throwable) {
                return SignInApiResult.NetworkError(cause)
            }

        if (response.status == HttpStatusCode.OK) {
            return try {
                val body = response.body<SignInResponse>()
                SignInApiResult.Success(
                    TokenPair(
                        accessToken = body.accessToken,
                        refreshToken = body.refreshToken,
                        accessExpiresAtEpochMillis = nowMillis() + body.expiresIn * 1000L,
                    ),
                )
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                SignInApiResult.NetworkError(cause)
            }
        }

        val parsed =
            try {
                response.body<BackendErrorBody>()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                null
            }
        return SignInApiResult.HttpError(
            status = response.status.value,
            code = parsed?.error?.code,
            appealToken = parsed?.appealToken,
            suspendedUntil = parsed?.suspendedUntil,
            retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
        )
    }

    /**
     * `POST /api/v1/auth/signup` (Mobile #4). Body is `{provider:"google", id_token, date_of_birth}`
     * plus an optional `invite_code` when [inviteCode] is non-blank (mobile-referral) — snake_case, NO
     * `device_fingerprint_hash` (design D4). Success is HTTP **`201 Created`** (not
     * `200`). On non-201 the [SignInApiResult.HttpError.status] is what `AuthRepository` keys on:
     * the `403 user_blocked` body is the FLAT `{"error":"user_blocked",...}` shape that
     * [BackendErrorBody] (nested parser) cannot decode, so [code] comes back `null` for it — that
     * is fine and expected, because the outcome mapping is status-driven (design D2). The `403`
     * body is deliberately NOT logged (`LogLevel.HEADERS` already excludes bodies).
     */
    suspend fun signUp(
        idToken: String,
        dateOfBirth: String,
        inviteCode: String? = null,
    ): SignInApiResult {
        val response: HttpResponse =
            try {
                client.post("/api/v1/auth/signup") {
                    contentType(ContentType.Application.Json)
                    setBody(
                        SignUpRequest(
                            provider = "google",
                            idToken = idToken,
                            dateOfBirth = dateOfBirth,
                            // Trim + drop a blank code so the `invite_code` key is omitted when not entered.
                            inviteCode = inviteCode?.trim()?.takeIf { it.isNotEmpty() },
                        ),
                    )
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                return SignInApiResult.NetworkError(cause)
            }

        if (response.status == HttpStatusCode.Created) {
            return try {
                val body = response.body<SignInResponse>()
                SignInApiResult.Success(
                    TokenPair(
                        accessToken = body.accessToken,
                        refreshToken = body.refreshToken,
                        accessExpiresAtEpochMillis = nowMillis() + body.expiresIn * 1000L,
                    ),
                    body.username,
                )
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                SignInApiResult.NetworkError(cause)
            }
        }

        // Best-effort parse of the NESTED envelope (400/401/409/503); the FLAT 403 body yields
        // null here — intentionally informational only, since the repository maps on `status`.
        val parsed =
            try {
                response.body<BackendErrorBody>()
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                null
            }
        return SignInApiResult.HttpError(
            status = response.status.value,
            code = parsed?.error?.code,
            appealToken = parsed?.appealToken,
            retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
        )
    }
}
