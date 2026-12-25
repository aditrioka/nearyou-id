package id.nearyou.app.auth

import id.nearyou.app.appeal.AppealSession
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.auth.AuthCircuitBreaker
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlin.time.Clock

/**
 * The single owner of the `POST /api/v1/auth/refresh` round-trip, shared by BOTH the reactive
 * (Ktor `Auth` bearer `refreshTokens`) path and the proactive on-resume trigger
 * (mobile-session-expiry-and-proactive-refresh, design D2).
 *
 * **Single-flight (the load-bearing contract):** a concurrent caller that arrives while a refresh
 * is already in flight **awaits and reuses** the in-flight result rather than issuing its own POST,
 * so an overlapping proactive + reactive pair performs **exactly ONE** network refresh (preserving
 * the shipped "Concurrent 401s … retry once" guarantee). Implemented as a leader/follower split over
 * a [Mutex] + a shared [CompletableDeferred]: the FIRST caller becomes the leader and performs the
 * POST **in its own coroutine** (so the round-trip stays on the caller's dispatcher — `runTest`-/
 * test-scheduler-friendly, never an orphaned background coroutine); every follower awaits the
 * leader's deferred and returns its `TokenPair`. The leader runs the POST under [NonCancellable] so a
 * cancellation of the LEADER's coroutine never poisons followers with a foreign `CancellationException`
 * — followers always observe a real outcome (rotated pair / `null` / transport failure).
 *
 * The [HttpClient] is passed **per call** (`refresh(client)`) rather than held as a field: both the
 * reactive `RefreshTokensParams.client` and the proactively-injected shared client are the same
 * singleton, and passing it avoids a Koin construction cycle (`HttpClient` ↔ `TokenRefresher`).
 *
 * Only our own server ends the session (#677): when it refuses the refresh token ([sessionRefusal]), or when the
 * store holds none, the refresh funnels through [SessionInvalidator.invalidate] → the reliable re-route to
 * `SignInScreen`. Any other failure (lost in transit, a `5xx`, a proxy's `403`, an unreadable `200`, …) is retried
 * ONCE immediately, because the server may already have rotated the token (#673). A second failure is NOT
 * swallowed: it propagates so the caller surfaces a connectivity error and the token pair is kept (no spurious
 * logout). A `429` (auth-endpoint-rate-limits) throws [RefreshRateLimitedException] without a retry and does NOT
 * invalidate either (a rate-limited refresh must never log the user, or any single-flight follower, out over a
 * transient cap).
 *
 * A refresh that SUCCEEDS but whose retried request still gets our server's `401` is terminal too: the shared client's
 * guard (`HttpClientFactory`) reports it through [invalidateRejected], single-flighted on the same lock.
 */
class TokenRefresher(
    private val tokenStore: TokenStore,
    private val sessionInvalidator: SessionInvalidator,
    private val appealSession: AppealSession = AppealSession(),
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private var inFlight: CompletableDeferred<TokenPair?>? = null

    /**
     * Refresh the access token, single-flighted across all callers. Returns the new [TokenPair] on
     * success, or `null` when the session is over: our server refused the refresh token, or a logout or new sign-in
     * replaced it meanwhile. Re-throws any other failure (so a connectivity error stays a connectivity error).
     *
     * [onlyIfStored]: start a refresh only while the store still holds this access token, for a caller that reacts to
     * an answer about that token. Checked under [mutex], so a late one never ends a session a second time.
     */
    suspend fun refresh(
        client: HttpClient,
        onlyIfStored: String? = null,
    ): TokenPair? {
        val (isLeader, deferred) =
            mutex.withLock {
                val existing = inFlight
                if (existing != null) {
                    false to existing
                } else if (onlyIfStored != null && tokenStore.read()?.accessToken != onlyIfStored) {
                    return null
                } else {
                    val fresh = CompletableDeferred<TokenPair?>()
                    inFlight = fresh
                    true to fresh
                }
            }
        if (!isLeader) {
            // Follower: await the in-flight refresh and REUSE its result — does NOT re-POST.
            return deferred.await()
        }
        return try {
            // Run the round-trip in a NonCancellable scope and publish to followers FROM INSIDE it.
            // A cancellation of the LEADER's coroutine (app-root teardown, a popped screen's reactive
            // call) must NOT surface as a refresh outcome: the old code caught it as a `Throwable` and
            // `completeExceptionally(CancellationException)`'d the shared deferred, which made every
            // FOLLOWER's `await()` rethrow that foreign CE — silently unwinding a follower whose own
            // request was never cancelled, so the original request failed WITHOUT `SessionInvalidator`
            // firing and the timeline stranded on its `SessionRedirect` placeholder (audit 2026-06-10,
            // finding 05-#16). NonCancellable lets the leader's POST finish, so followers always observe
            // a real outcome — a rotated `TokenPair`, `null` (session invalidated), or a transport
            // failure — and the leader's own cancellation still resurfaces at its caller's next suspend.
            withContext(NonCancellable) {
                val result = performRefresh(client)
                deferred.complete(result)
                result
            }
        } catch (cancellation: CancellationException) {
            // Module convention (mirrors AuthApiClient): a GENUINE cancellation of this caller propagates as
            // cancellation, and a foreign CE is never republished to followers. The leader's own cancellation is
            // suppressed above, but the round-trip itself can throw one (client/engine closed at teardown)
            // before the deferred is completed: fail it as a transport-style error so no follower or
            // `invalidateRejected` waiter hangs (a no-op when the deferred is already completed), and surface
            // the same error to this caller unless it really was cancelled, so its screen gets an outcome.
            val failure = IllegalStateException("Token refresh was cancelled", cancellation)
            deferred.completeExceptionally(failure)
            currentCoroutineContext().ensureActive()
            throw failure
        } catch (cause: Throwable) {
            // A real (non-cancellation) failure — publish it to any follower (so it does not hang),
            // then propagate so the caller surfaces a connectivity error.
            deferred.completeExceptionally(cause)
            throw cause
        } finally {
            // Clear the in-flight slot even if the leader's coroutine was cancelled: the suspend lock
            // acquisition must itself be uncancellable, or a cancelled leader would strand a finished
            // deferred in `inFlight` and trap the next caller as a follower of an already-done refresh.
            withContext(NonCancellable) { mutex.withLock { if (inFlight === deferred) inFlight = null } }
        }
    }

    /**
     * The server rejected [rejectedAccessToken] with a `401` on the bearer plugin's retry, i.e. AFTER a
     * successful refresh (#595: user deleted, `token_version` bumped). Terminal, so invalidate the session
     * exactly as a refused refresh does, but only while the store still holds that token:
     *  - concurrent rejected retries invalidate ONCE (the first clears the store, the rest no longer match);
     *  - a token a newer refresh has superseded never ends the newer session. A sign-in writes the store
     *    outside this lock, which is safe only because no sign-in starts while the rejected token is stored.
     * An ACTIVE refresh decides first: await it (any outcome) and re-check. The check-then-invalidate holds
     * [mutex], which a refresh leader needs to start, so no refresh interleaves between the two.
     */
    suspend fun invalidateRejected(rejectedAccessToken: String) {
        while (true) {
            val pending =
                mutex.withLock {
                    // A completed deferred whose leader has not reached its `finally` yet is NOT in flight.
                    val active = inFlight?.takeIf { it.isActive }
                    if (active == null && tokenStore.read()?.accessToken == rejectedAccessToken) {
                        // NonCancellable like the refresh path: a caller popped mid-clear must not leave the store
                        // cleared without the re-route signal.
                        withContext(NonCancellable) { sessionInvalidator.invalidate() }
                    }
                    active
                } ?: return
            try {
                pending.await()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // The in-flight refresh failed without a refusal: the store is unchanged, so re-check.
            }
        }
    }

    private suspend fun performRefresh(client: HttpClient): TokenPair? {
        val refreshToken = storedRefreshToken()
        if (refreshToken == null) {
            sessionInvalidator.invalidate()
            return null
        }
        val answer =
            try {
                postRefresh(client, refreshToken)
            } catch (_: IOException) {
                // #673: a refresh that fails without a refusal may still have rotated on the server. On staging,
                // a Cloud Run cold start answered at ~16.5 s, after the 15 s request timeout. Kept, the old refresh token
                // is replayed on the next refresh, and a replay later than the server's 30 s overlap is reuse detection:
                // the family is revoked and every device is signed out. Retrying now lands inside that overlap, so the
                // server answers 200. A second client.post also gets its own 15 s timeout budget.
                // ponytail: one immediate retry; a response lost AND a failed retry (offline right after the server
                // commits) still ends in reuse detection later, which only a server-side grace could absorb (#676).
                postRefresh(client, refreshToken)
            }
        // A logout or a new sign-in replaced the pair while the POST ran (neither takes [mutex]). The answer is about a
        // session that is gone: writing its tokens would sign the user back in, and a refusal would end the new session.
        if (storedRefreshToken() != refreshToken) return null
        val body = answer.tokens
        if (body == null) {
            // Our server refused the token (terminal) → clear the store + signal the re-route. For a ban, the appeal
            // token is stashed first, so the sign-in screen opens on the ban and its appeal entry. Without one (an
            // older server) a suspension cannot be told from a permanent ban: the plain session-expired notice stays.
            answer.refusal?.takeIf { it.error?.code == ACCOUNT_BANNED }?.let { ban ->
                ban.appealToken?.let { appealSession.set(it, parseSuspendedUntil(ban.suspendedUntil)) }
            }
            sessionInvalidator.invalidate()
            return null
        }
        val tokens =
            TokenPair(
                accessToken = body.accessToken,
                refreshToken = body.refreshToken,
                accessExpiresAtEpochMillis = nowMillis() + body.expiresIn * 1000L,
            )
        tokenStore.write(tokens)
        return tokens
    }

    /**
     * Read twice on `null`, because the platform stores also answer `null` when the Keystore or Keychain cannot be read
     * just now. Taking that for a logout would delete a good pair, or drop a rotated one, which ends in reuse detection.
     */
    private suspend fun storedRefreshToken(): String? = (tokenStore.read() ?: tokenStore.read())?.refreshToken

    /** The new [tokens], or our server's [refusal] of the token. */
    private class RefreshAnswer(val tokens: SignInResponse?, val refusal: BackendErrorBody? = null)

    /** One round-trip. An answer that is neither the new tokens nor our server's refusal throws. */
    private suspend fun postRefresh(
        client: HttpClient,
        refreshToken: String,
    ): RefreshAnswer {
        val response =
            client.post("/api/v1/auth/refresh") {
                // Equivalent to `RefreshTokensParams.markAsRefreshTokenRequest()`: tag the request with
                // the AuthCircuitBreaker attribute so the shared `Auth` plugin does NOT attempt a
                // refresh-on-401 of the refresh POST itself (which would re-enter this single-flight and
                // deadlock the Mutex). The member-extension is only callable inside the `refreshTokens { }`
                // block; the proactive path issues the POST here, so the same attribute is set directly.
                attributes.put(AuthCircuitBreaker, Unit)
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(refreshToken))
            }
        if (response.status == HttpStatusCode.TooManyRequests) {
            // auth-endpoint-rate-limits: a 429 is NOT a refusal. Do NOT invalidate the session — that would log the
            // user (and, via the shared single-flight deferred, every FOLLOWER) out over a transient cap, the precise
            // CGNAT failure the change prevents. Not an IOException, so [performRefresh] does not retry it.
            throw RefreshRateLimitedException(response.headers[HttpHeaders.RetryAfter]?.toLongOrNull())
        }
        response.sessionRefusal()?.let { return RefreshAnswer(tokens = null, refusal = it) }
        // Everything else says nothing about the refresh token: a 5xx (a Cloud Run 503 while an instance starts), a
        // proxy's 4xx or 3xx, a 200 that holds no tokens. The status only, and no cause: a decoding error quotes the
        // body, which can hold tokens.
        return (if (response.status.isSuccess()) response.bodyOrNull<SignInResponse>() else null)?.let { RefreshAnswer(it) }
            ?: throw IOException("Token refresh failed: HTTP ${response.status.value}")
    }
}

/** `error.code` of the `403` for a banned account, suspended ones included: at sign-in, on a refresh and on authenticated routes. */
internal const val ACCOUNT_BANNED = "account_banned"

/**
 * The error body, when this answer is our own server refusing the session (#677): a `401` or `403` with it. The status
 * alone is not enough, because Cloudflare and Google's front end answer `401`/`403` too. The code is not checked
 * against a list: a code added to the server later must still sign out an older app, or it would keep a dead token.
 *
 * [ErrorEnvelope.code] is a String under a strict Json, so Google's numeric `{"error":{"code":403}}` does not decode.
 * Do not read it through `jsonPrimitive.content`, which turns a number into text.
 */
internal suspend fun HttpResponse.sessionRefusal(): BackendErrorBody? =
    if (status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden) {
        bodyOrNull<BackendErrorBody>()?.takeUnless { it.error?.code.isNullOrEmpty() }
    } else {
        null
    }

/** The decoded body, or `null` when it is not a [T]. */
internal suspend inline fun <reified T> HttpResponse.bodyOrNull(): T? =
    try {
        body<T>()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        null
    }

/**
 * A `429` from `POST /api/v1/auth/refresh` (auth-endpoint-rate-limits). Transient / retryable — the
 * session is NOT invalidated and the persisted token pair is preserved; the caller should back off
 * and retry. Distinct from our server's refusal, which invalidates. [retryAfterSeconds]
 * is the parsed `Retry-After` hint (null when absent).
 */
class RefreshRateLimitedException(
    val retryAfterSeconds: Long?,
) : Exception("Refresh rate-limited; retry after ${retryAfterSeconds ?: "?"}s")
