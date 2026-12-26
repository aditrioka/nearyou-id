package id.nearyou.app.auth

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.data.guest.GuestTokenStore
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.infra.amplitude.AnalyticsTracker
import id.nearyou.app.infra.amplitude.NoOpAnalyticsTracker
import id.nearyou.app.infra.sentry.CrashReporter
import id.nearyou.app.infra.sentry.NoOpCrashReporter
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Upper bound on the sign-in RevenueCat identity bind (premium-entitlement-lifecycle) — sign-in never waits longer. */
internal val IDENTITY_SYNC_TIMEOUT = 3.seconds

/** Upper bound on the sign-in consent reconcile (consent-read-reconcile) — runs concurrently with the identity bind. */
internal val CONSENT_RECONCILE_TIMEOUT = 3.seconds

/**
 * The auth orchestration contract consumed by `SignInScreen` / `AgeGateScreen` / `RootRouterScreen`.
 * The production binding is [AuthRepository]; commonTest substitutes a `FakeAuthFlow` so screen
 * tests can drive a specific outcome / assert (non-)invocation without a backend.
 */
interface AuthFlow {
    suspend fun signInWithGoogle(): SignInOutcome

    /**
     * The Mobile #4 signup-new-user flow. [idToken] is the verified Google ID token carried from
     * the sign-in `404 user_not_found` (reused, NOT re-fetched — design D3); [dateOfBirth] is the
     * picked DOB; [inviteCode] is the OPTIONAL referral code typed on the age gate (mobile-referral) —
     * forwarded to the signup call as `invite_code` when non-blank, omitted otherwise. Returns the
     * status-driven [SignUpOutcome] (design D8).
     */
    suspend fun signUpWithGoogle(
        idToken: String,
        dateOfBirth: LocalDate,
        inviteCode: String? = null,
    ): SignUpOutcome

    suspend fun isAuthenticated(): Boolean

    /**
     * True once the server refused a sign-up on this device, for whatever reason (`mobile-guest-browse`): the
     * app then opens on the sign-in screen, not the guest feed. The next successful sign-in or sign-up clears it.
     */
    suspend fun isGuestBrowsingClosed(): Boolean

    /**
     * The best-effort server-side revoke for a voluntary logout (`mobile-settings` § logout,
     * logout-revocation): `POST /api/v1/auth/logout` with the stored refresh token + [fcmToken] (null omits
     * the key), issued BEFORE the caller's local wipe — the call needs the still-stored Bearer. No stored
     * token → nothing to revoke. Never throws for a transport / non-2xx failure; logout MUST complete locally
     * even fully offline (the caller still guards it).
     */
    suspend fun revokeSession(fcmToken: String?)

    /**
     * Drops the shared client's cached bearer tokens. A logout calls it right after wiping the store, so no
     * request before the next session (that session's sign-in POST included) carries the signed-out token,
     * which stays valid ≤ 15 min (logout does not bump `token_version`). No-op for fakes.
     */
    fun clearCachedBearerTokens() = Unit
}

/**
 * Orchestrates the end-to-end sign-in flow: Google ceremony → backend `/signin` → token
 * persistence → outcome emission. Maps every observed result onto exactly one
 * [SignInOutcome] per `design.md` Decision 7 — there is NO generic "sign-in failed"
 * fallthrough.
 *
 * Concurrency: a double-tap on the CTA while a sign-in is in flight is rejected by the
 * [signInMutex] tryLock guard (returns [SignInOutcome.Cancelled] without re-invoking the
 * ceremony) per the spec scenario "Double-tap on CTA rejects the second concurrent invocation".
 *
 * Auto-retry: a `401 invalid_id_token` triggers ONE automatic re-run of the Google ceremony
 * within the same `signInWithGoogle()` call (the retry budget is per-call, so it naturally
 * resets across SignInScreen re-entries — the spec's "screen-state-local counter").
 */
class AuthRepository(
    private val googleSignIn: GoogleSignInGateway,
    private val authApiClient: AuthApiClient,
    private val tokenStore: TokenStore,
    private val sessionInvalidator: SessionInvalidator,
    // Diagnostic sink for non-user-facing error detail (Google ceremony Failed message,
    // network cause). MobileModule wires the real DiagnosticSink (→ Sentry breadcrumbs); defaults
    // no-op for tests. MUST NOT carry tokens (none are passed here).
    private val diagnosticLog: (String) -> Unit = {},
    // mobile-crash-reporting — correlate crashes to the signed-in user (opaque JWT `sub` only) on a
    // successful sign-in/signup. Defaults no-op so existing constructions/tests are unaffected;
    // MobileModule binds the real reporter.
    private val crashReporter: CrashReporter = NoOpCrashReporter,
    // content-moderation-appeal: on a banned/suspended `403`, the limited appeal token from the response
    // body is stashed here so the appeal screen (reached via the Banned outcome) can submit with it.
    // Defaulted so existing constructions/tests are unaffected; MobileModule binds the shared single.
    private val appealSession: AppealSession = AppealSession(),
    // mobile-amplitude-analytics — consent-gated tracker for signup_completed. Defaults no-op so existing
    // constructions/tests are unaffected; MobileModule binds the real ConsentGatedAnalyticsTracker.
    private val analytics: AnalyticsTracker = NoOpAnalyticsTracker,
    // premium-entitlement-lifecycle (#490) — binds the RevenueCat identity to the new users.id on sign-in /
    // sign-up success. Null (tests) skips it; a failed sync never blocks sign-in (resume / pre-purchase heal).
    private val premiumEntitlement: PremiumEntitlementSession? = null,
    // consent-read-reconcile — mirrors the account's server consent onto the device on sign-in, so a returning
    // account on a new device honors its server-side choices. Null (tests) skips it; a failure never blocks sign-in.
    private val consentReconciler: ConsentReconciler? = null,
    // mobile-guest-browse — remembers a refused sign-up on the device. Null (tests) skips it.
    private val guestTokenStore: GuestTokenStore? = null,
    // mobile-onboarding — remembers that a new account has not finished onboarding. Null (tests) skips it.
    private val onboardingStore: OnboardingStore? = null,
) : AuthFlow {
    private val signInMutex = Mutex()
    private val signUpMutex = Mutex()

    /**
     * Bind RevenueCat to the just-signed-in user, but never let a slow vendor call hold sign-in: bounded by
     * [IDENTITY_SYNC_TIMEOUT]. A timed-out call is healed by the app-root resume sync and, decisively, the
     * pre-purchase sync (which refuses to purchase unless identified).
     */
    private suspend fun bindBillingIdentity() {
        premiumEntitlement?.let { session -> withTimeoutOrNull(IDENTITY_SYNC_TIMEOUT) { session.syncIdentity() } }
    }

    /** Sign-in post-steps: the billing bind and the consent reconcile run concurrently, each bounded. */
    private suspend fun afterSignIn() {
        coroutineScope {
            launch { bindBillingIdentity() }
            launch { consentReconciler?.let { reconcileConsent(it) } }
        }
    }

    /**
     * The read already maps every transport / HTTP / parse failure to "unavailable"; this also contains a local
     * throw (the snapshot store, the crash SDK's init/close) — the tokens are persisted, so sign-in has succeeded
     * and must not throw past it (nor cancel the sibling billing bind).
     */
    private suspend fun reconcileConsent(reconciler: ConsentReconciler) {
        try {
            withTimeoutOrNull(CONSENT_RECONCILE_TIMEOUT) { reconciler.reconcile() }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (cause: Throwable) {
            diagnosticLog("consent_reconcile_failed: ${cause::class.simpleName}")
        }
    }

    /**
     * A new session must never ride the previous session's state: the Auth plugin caches the loaded tokens
     * (and logout does not bump `token_version` — the old access token stays valid ≤ 15 min), and the device
     * consent mirror belongs to whoever signed in last. Sign-in then reconciles the mirror from the server;
     * sign-up fills it at ConsentScreen. The mirror is cleared BEFORE the tokens are persisted, so a process death
     * between the two can never leave the new session's tokens beside the previous account's consent. The pending
     * onboarding ([newUsername]; `null` on a sign-in, which shows none) is stored before the tokens for the same reason.
     */
    private suspend fun startSession(
        tokens: TokenPair,
        newUsername: String?,
    ) {
        consentReconciler?.clear()
        onboardingStore?.setPendingUsername(newUsername)
        tokenStore.write(tokens)
        authApiClient.clearCachedBearerTokens()
        guestTokenStore?.setClosed(false)
    }

    override suspend fun isGuestBrowsingClosed(): Boolean = guestTokenStore?.isClosed() ?: false

    override fun clearCachedBearerTokens() = authApiClient.clearCachedBearerTokens()

    override suspend fun signInWithGoogle(): SignInOutcome {
        if (!signInMutex.tryLock()) {
            // A sign-in is already in flight — reject the concurrent invocation silently
            // (no second ceremony, no second token write). Cancelled = no error banner.
            return SignInOutcome.Cancelled
        }
        return try {
            attemptSignIn(allowRetry = true)
        } finally {
            signInMutex.unlock()
        }
    }

    /** True when a persisted [TokenPair] exists. The Ktor `Auth` plugin refreshes a stale
     *  access token lazily on the first authenticated call; if the refresh token is itself
     *  expired/revoked the backend rejects it, `SessionInvalidator` clears the store, and the
     *  next launch reads `null` here. (We do not track the refresh-token expiry client-side;
     *  the strictly-future access-expiry comparison the spec mentions is the Auth plugin's
     *  `loadTokens` concern, not a routing gate.) */
    override suspend fun isAuthenticated(): Boolean {
        val tokens = tokenStore.read() ?: return false
        // Session restore (cold start, RootRouter): sign-in does not re-run, so re-correlate crashes to the
        // persisted user here (mobile-crash-reporting, #492).
        decodeJwtSubject(tokens.accessToken)?.let(crashReporter::setUser)
        return true
    }

    /** [AuthApiClient.logout] swallows transport / non-2xx failures, so this never throws for those. With an
     *  expired access token the call refreshes first, and the refusal for a banned account stashes an appeal token: a
     *  sign-out keeps none. */
    override suspend fun revokeSession(fcmToken: String?) {
        val refreshToken = tokenStore.read()?.refreshToken ?: return
        try {
            authApiClient.logout(refreshToken, fcmToken)
        } finally {
            appealSession.clear()
        }
    }

    // handleTerminal401 was removed by the 2026-06-10 audit (finding 05-#8): it had no
    // production caller and its KDoc claimed a re-route responsibility that has been
    // owned by TokenRefresher → SessionInvalidator (+ SessionExpiryEffect) since #172 —
    // a duplicated session-invalidation seam inviting a second, conflicting wiring.

    private suspend fun attemptSignIn(allowRetry: Boolean): SignInOutcome =
        when (val ceremony = googleSignIn.signIn()) {
            is GoogleSignInResult.UserCancelled -> SignInOutcome.Cancelled
            is GoogleSignInResult.Failed -> {
                diagnosticLog("google_sign_in_failed: ${ceremony.message}")
                SignInOutcome.NetworkError
            }
            is GoogleSignInResult.Success -> exchangeIdToken(ceremony.idToken, allowRetry)
        }

    private suspend fun exchangeIdToken(
        idToken: String,
        allowRetry: Boolean,
    ): SignInOutcome =
        when (val api = authApiClient.signIn(idToken)) {
            is SignInApiResult.Success -> {
                startSession(api.tokens, newUsername = null)
                // Drop any appeal token from an earlier banned attempt: a held token means "on the banned
                // sign-in path", so a stale one would route the signed-in appeal read through it (#390).
                appealSession.clear()
                afterSignIn()
                // After the reconcile, so the crash user is attached to the SDK state the account's consent
                // leaves running (belt-and-braces: a re-init also re-applies the stored user).
                decodeJwtSubject(api.tokens.accessToken)?.let(crashReporter::setUser)
                SignInOutcome.Success
            }
            is SignInApiResult.NetworkError -> {
                // Type only: the message of a decoding error quotes the body, which holds tokens.
                diagnosticLog("signin_network_error: ${api.cause::class.simpleName}")
                SignInOutcome.NetworkError
            }
            is SignInApiResult.HttpError ->
                when {
                    // 404 user_not_found is NOT an error — carry the verified Google id_token into
                    // the age-gate/signup flow (Mobile #4 MODIFIED routing). The screen navigates
                    // to AgeGateScreen; no on-SignInScreen banner. A re-check from the banned screen
                    // (#648) can land here (account deleted meanwhile): drop the stale appeal token.
                    // Only the backend's `user_not_found` 404 is this signal; any other 404 (an edge
                    // misroute) falls through to the connectivity state below.
                    api.status == 404 && api.code == "user_not_found" -> {
                        appealSession.clear()
                        SignInOutcome.NoAccount(idToken)
                    }
                    // Only the backend's `account_banned` 403 is a ban; any other 403 (an edge/WAF
                    // block in front of the origin) falls through to the connectivity state below
                    // instead of showing ban copy to a user who isn't banned.
                    api.status == 403 && api.code == ACCOUNT_BANNED -> {
                        // appeal-sign-in-ban-distinction: branch on `suspended_until` null-ness.
                        // A non-null (parseable) timestamp ⇒ suspension copy; null OR absent OR unparseable
                        // ⇒ permanent-ban copy (the safe degrade). Both get the appeal entry; the server
                        // re-derives eligibility on submit. `SignInOutcome.Banned` carries the parsed expiry so #208 can
                        // reuse it for a countdown without a second wire field.
                        val suspendedUntil = parseSuspendedUntil(api.suspendedUntil)
                        // Stash the limited appeal token (when present) so the appeal screen can submit.
                        api.appealToken?.let { appealSession.set(it, suspendedUntil) }
                        SignInOutcome.Banned(suspendedUntil)
                    }
                    api.status == 401 ->
                        // invalid_id_token: re-run the Google ceremony ONCE for a fresh token,
                        // then re-submit. A second 401 is terminal.
                        if (allowRetry) attemptSignIn(allowRetry = false) else SignInOutcome.InvalidIdToken
                    // 429 from the auth-endpoint limiter (auth-endpoint-rate-limits): a defined
                    // rate-limited state with a Retry-After hint — NOT a generic NetworkError.
                    api.status == 429 -> SignInOutcome.RateLimited(api.retryAfterSeconds)
                    api.status in 500..599 -> SignInOutcome.NetworkError
                    // Unenumerated status: treat as a connectivity/server problem (a defined
                    // state) rather than a generic "failed" fallthrough.
                    else -> SignInOutcome.NetworkError
                }
        }

    /**
     * The Mobile #4 signup-new-user orchestration: `POST /api/v1/auth/signup` (reusing the carried
     * Google [idToken]) → token persistence on `201` → a status-driven [SignUpOutcome] (design D8).
     *
     * Concurrency: a double-tap while a signup is in flight is rejected by the [signUpMutex]
     * tryLock guard (returns [SignUpOutcome.Cancelled] — no second `/signup`, no second token
     * write), mirroring [signInWithGoogle]'s defense.
     *
     * Token refresh: a `401 invalid_id_token` (the carried token staled between the sign-in `404`
     * and the DOB submission) triggers ONE fresh `GoogleSignInClient.signIn()` + retry within this
     * call; a second consecutive `401` is terminal ([SignUpOutcome.InvalidIdToken]) — the ceremony
     * is never invoked a third time.
     */
    override suspend fun signUpWithGoogle(
        idToken: String,
        dateOfBirth: LocalDate,
        inviteCode: String?,
    ): SignUpOutcome {
        if (!signUpMutex.tryLock()) {
            // A signup is already in flight — reject the concurrent invocation silently.
            return SignUpOutcome.Cancelled
        }
        return try {
            // ISO-8601 YYYY-MM-DD (kotlinx-datetime LocalDate.toString()), per the auth-signup wire.
            attemptSignUp(idToken, dateOfBirth.toString(), inviteCode, allowRetry = true)
        } finally {
            signUpMutex.unlock()
        }
    }

    /**
     * Status-driven `/signup` outcome mapping (design D2/D8) — keyed on HTTP status / transport
     * type, NEVER on a parsed `error.code` (the `403` body is the flat `{"error":"user_blocked"}`
     * shape with no `code`). Exhaustive over the documented results with no generic-failure
     * fallthrough: `201`→Success, `403`→Blocked, `409`→AccountExists, `401`→one refresh+retry then
     * terminal, `400`/`503`/`5xx`/IO→[SignUpOutcome.RetryableError].
     */
    private suspend fun attemptSignUp(
        idToken: String,
        dateOfBirth: String,
        inviteCode: String?,
        allowRetry: Boolean,
    ): SignUpOutcome =
        when (val api = authApiClient.signUp(idToken, dateOfBirth, inviteCode)) {
            is SignInApiResult.Success -> {
                startSession(api.tokens, newUsername = api.username.orEmpty())
                // Drop any appeal token from an earlier banned attempt: a held token means "on the banned
                // sign-in path", so a stale one would route the signed-in appeal read through it (#390).
                appealSession.clear()
                val sub = decodeJwtSubject(api.tokens.accessToken)
                sub?.let(crashReporter::setUser)
                // mobile-amplitude-analytics — emit signup_completed (consent-gated downstream); the user
                // id is the just-issued token's `sub`.
                sub?.let { analytics.track("signup_completed", it) }
                bindBillingIdentity()
                SignUpOutcome.Success
            }
            is SignInApiResult.NetworkError -> {
                diagnosticLog("signup_network_error: ${api.cause::class.simpleName}")
                SignUpOutcome.RetryableError
            }
            is SignInApiResult.HttpError ->
                when {
                    // 403 user_blocked — under-18 OR already-rejected identifier (byte-identical
                    // flat bodies). Status-driven (D2): a code-based map would misroute it to the
                    // retryable fallthrough since the flat body has no parseable `error.code`. No
                    // token write, no nav; the screen shows the local age_gate_under18_blocked copy.
                    api.status == 403 -> {
                        guestTokenStore?.setClosed(true)
                        SignUpOutcome.Blocked
                    }
                    api.status == 409 -> SignUpOutcome.AccountExists
                    // invalid_id_token: refresh the Google token ONCE and retry; a second 401 is
                    // terminal (the inner attempt below runs with allowRetry = false).
                    api.status == 401 ->
                        if (allowRetry) refreshTokenAndRetrySignUp(dateOfBirth, inviteCode) else SignUpOutcome.InvalidIdToken
                    // 429 from the auth-endpoint limiter (auth-endpoint-rate-limits): a defined
                    // rate-limited state with a Retry-After hint — NOT the generic RetryableError.
                    api.status == 429 -> SignUpOutcome.RateLimited(api.retryAfterSeconds)
                    // 400 invalid_request is not expected from a well-formed picker submission —
                    // surface it as retryable WITH a logged diagnostic (not a silent no-op/crash).
                    api.status == 400 -> {
                        diagnosticLog("signup_invalid_request: status=400 code=${api.code}")
                        SignUpOutcome.RetryableError
                    }
                    // 5xx incl. 503 username_generation_failed, and any unenumerated status: a
                    // defined retryable state (signin_error_network + cta_retry), NOT a generic
                    // "signup failed" fallthrough.
                    else -> SignUpOutcome.RetryableError
                }
        }

    /**
     * On `401 invalid_id_token`, re-run the Google ceremony ONCE for a fresh token then retry
     * `/signup` (allowRetry = false, so a second 401 yields [SignUpOutcome.InvalidIdToken]). A
     * cancelled refresh sheet is treated as terminal token-invalid; a failed ceremony is a
     * retryable connectivity problem (mirroring the sign-in `Failed`→NetworkError mapping).
     */
    private suspend fun refreshTokenAndRetrySignUp(
        dateOfBirth: String,
        inviteCode: String?,
    ): SignUpOutcome =
        when (val ceremony = googleSignIn.signIn()) {
            is GoogleSignInResult.Success -> attemptSignUp(ceremony.idToken, dateOfBirth, inviteCode, allowRetry = false)
            is GoogleSignInResult.UserCancelled -> SignUpOutcome.InvalidIdToken
            is GoogleSignInResult.Failed -> {
                diagnosticLog("signup_refresh_ceremony_failed: ${ceremony.message}")
                SignUpOutcome.RetryableError
            }
        }
}

/**
 * appeal-sign-in-ban-distinction: parse the raw `suspended_until` from the `account_banned` 403
 * into an [Instant], or `null` for a permanent ban. The discriminator is null-ness, so an absent
 * field, an explicit `null`, OR an unparseable value all collapse to `null` (the safe degrade to
 * the permanent sub-state). A non-null value already in the PAST still parses to a non-null
 * [Instant] (suspension sub-state) — null-ness, not future-ness, is the discriminator.
 */
internal fun parseSuspendedUntil(raw: String?): Instant? = raw?.let { runCatching { Instant.parse(it) }.getOrNull() }

/**
 * The six distinct UI states from Decision 7. (Seven RESULT rows converge into six OUTCOMES:
 * `GoogleSignInResult.Failed` and HTTP-5xx/network-IO both map to [NetworkError].)
 */
sealed interface SignInOutcome {
    data object Success : SignInOutcome

    /**
     * `404 user_not_found` — no account yet for this verified Google identity. Carries the
     * verified [idToken] from the `GoogleSignInResult.Success` so the screen can navigate to
     * `AgeGateScreen` and the signup flow reuses it without a second Google ceremony (Mobile #4
     * MODIFIED routing, design D3). NOT an error state — no on-`SignInScreen` banner.
     */
    data class NoAccount(val idToken: String) : SignInOutcome

    /**
     * `403 account_banned` — the matched account is under a moderation action. The sub-state is the
     * null-ness of [suspendedUntil] (appeal-sign-in-ban-distinction):
     * - **non-null** (the ISO-8601 suspension expiry, even if already in the past) ⇒ a 7-day
     *   suspension → the suspension copy.
     * - **null** (a permanent ban, OR an older backend that omits / sends an unparseable field —
     *   the safe degrade) ⇒ the permanent-ban copy.
     *
     * Both sub-states surface the "Ajukan banding" appeal entry (per `mobile-appeal`,
     * mobile-permanent-ban-appeal #503).
     *
     * The limited appeal token is captured into the appeal-session holder BEFORE this outcome is
     * built (capture is sub-state-independent). [suspendedUntil] is carried (not just a boolean) so
     * follow-up #208 can render a suspension countdown from the same value without a second field.
     */
    data class Banned(val suspendedUntil: Instant?) : SignInOutcome

    data object InvalidIdToken : SignInOutcome

    data object NetworkError : SignInOutcome

    /**
     * `429 Too Many Requests` from the auth-endpoint rate limiter (auth-endpoint-rate-limits).
     * [retryAfterSeconds] is the parsed `Retry-After` hint (null when absent). Surfaced as a static
     * "too many attempts, try again shortly" copy — NOT the generic [NetworkError] state.
     */
    data class RateLimited(val retryAfterSeconds: Long?) : SignInOutcome

    data object Cancelled : SignInOutcome
}
