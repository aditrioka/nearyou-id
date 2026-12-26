package id.nearyou.app.network

import id.nearyou.app.auth.ACCOUNT_BANNED
import id.nearyou.app.auth.BackendErrorBody
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenRefresher
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.auth.bodyOrNull
import id.nearyou.app.auth.sessionRefusal
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.AuthCircuitBreaker
import io.ktor.client.plugins.auth.authProviders
import io.ktor.client.plugins.auth.providers.BearerAuthProvider
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.bearer
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

/**
 * commonMain-safe default [Logger]. Ktor's `Logger.SIMPLE` / `Logger.DEFAULT` are declared in
 * platform source sets only, so a shared default must be defined here. Only ever used when
 * `installLogging` is true (debug builds) — release builds never install the Logging plugin.
 */
private object PrintlnLogger : Logger {
    override fun log(message: String) {
        println(message)
    }
}

/**
 * Masks the VALUE of any `lat` / `lng` / `coord…` / `q` URL query parameter in a log line, so the
 * now-real viewer coordinate and search text never reach debug logs via the `HttpClient`'s request-line logging
 * (`LogLevel.HEADERS` logs the URL incl. its query string; the `Authorization`-header `sanitizeHeader`
 * does NOT cover query params). Per `openspec/specs/mobile-location` § "Coordinate query parameters
 * are masked in HTTP-client logs". Anchored to a `?`/`&` boundary so only whole param names match
 * (e.g. `radius_m` is untouched); case-insensitive. `q` (`mobile-chat` § "The conversation list searches by
 * person"): people and posts are searched by it, so what someone looks for stays out of the log.
 */
private val PRIVATE_QUERY_PARAM_REGEX = Regex("([?&](?:lat|lng|coord[a-z]*|q)=)[^&#\\s]*", RegexOption.IGNORE_CASE)

private fun maskPrivateQueryParams(message: String): String =
    PRIVATE_QUERY_PARAM_REGEX.replace(message) { match -> match.groupValues[1] + "***" }

/**
 * Decorates a [Logger] so every emitted line has its coordinate query-param values masked before it
 * reaches the underlying logger (incl. a capturing test logger). Composes with the
 * `Authorization`-header `sanitizeHeader`: the header sanitizer never sees the URL query string, so
 * this closes the coordinate leak that sanitizer cannot.
 */
private class CoordinateMaskingLogger(
    private val delegate: Logger,
) : Logger {
    override fun log(message: String) {
        delegate.log(maskPrivateQueryParams(message))
    }
}

/**
 * Builds the single shared [HttpClient] for `:mobile:app`.
 *
 * 5.5a test strategy: [create] takes `apiBaseUrl` as a **parameter** (option (b)) rather than
 * reading the `expect val apiBaseUrl` directly, so commonTest can pass a fixed
 * `"http://test.local"` while production passes the platform value via Koin. No commonTest
 * source-set `actual` for `apiBaseUrl` is needed.
 *
 * Plugins (per `openspec/specs/mobile-auth-signin/spec.md` § "Ktor HTTP client attaches
 * Bearer token and handles 401 refresh"):
 *  - `ContentNegotiation(Json { ignoreUnknownKeys = true; explicitNulls = false })`.
 *  - `Auth { bearer { loadTokens … ; refreshTokens … } }` — the built-in concurrent-refresh
 *    queue is the canonical mechanism; callers MUST NOT reimplement 401-retry. The
 *    `refreshTokens` callback **delegates the round-trip to [TokenRefresher]** (single-flight
 *    shared with the proactive on-resume trigger, mobile-session-expiry-and-proactive-refresh D2);
 *    when our server refuses the refresh token, [TokenRefresher] invokes [SessionInvalidator.invalidate] (clears
 *    tokens + signals re-route) and the callback returns `null` so the plugin surfaces a terminal 401. Any other
 *    failed refresh is retried once and then throws, keeping the tokens (#673, #677).
 *  - `TerminalUnauthorized` guard, installed just before `Auth` so it wraps it (#595): a `401` on the
 *    plugin's retry after a SUCCESSFUL refresh is terminal too when our server sent it, and goes through
 *    [TokenRefresher.invalidateRejected] (single-flight, current-token-only). With the refused-refresh path
 *    above, these are the only places the app invalidates on a `401`; repositories only map it to their
 *    session-redirect state. The same guard turns our server's `403 account_banned` on any request into a refresh.
 *  - `Logging` — installed ONLY when [installLogging] (debug builds). `LogLevel.HEADERS`
 *    (never `ALL`, which would log the raw refresh-token request body) + a mandatory
 *    `sanitizeHeader` masking `Authorization` to `***` + a [CoordinateMaskingLogger] wrapper that
 *    masks `lat`/`lng`/`coord…` query-param VALUES (the Nearby coordinate travels in the URL query,
 *    which the header sanitizer cannot reach) — `mobile-location-permission-flow`.
 *  - `DefaultRequest { url(apiBaseUrl) }`.
 */
object HttpClientFactory {
    fun create(
        apiBaseUrl: String,
        tokenStore: TokenStore,
        sessionInvalidator: SessionInvalidator,
        engine: HttpClientEngine,
        installLogging: Boolean,
        // Production always installs the cross-platform HttpTimeout budgets (06-#1).
        // Tests that drive kotlinx-coroutines VIRTUAL time with deliberately-suspended
        // MockEngines pass false — virtual time skips the 15 s killer delay instantly,
        // which would fail the request before the test's gated engine ever responds.
        installTimeouts: Boolean = true,
        logger: Logger = PrintlnLogger,
        nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
        // The single-flight refresh round-trip (D2). Defaulted so existing call sites/tests that only
        // exercise the reactive path need no change; MobileModule passes the shared Koin single so the
        // proactive trigger and the bearer plugin funnel through ONE instance. NOTE: [nowMillis] only
        // feeds THIS default TokenRefresher (the client itself reads no clock) — when MobileModule injects
        // the shared single, the factory's [nowMillis] is unused in production.
        tokenRefresher: TokenRefresher = TokenRefresher(tokenStore, sessionInvalidator, nowMillis = nowMillis),
    ): HttpClient {
        val jsonConfig =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }

        return HttpClient(engine) {
            install(ContentNegotiation) {
                json(jsonConfig)
            }

            // Uniform cross-platform budgets (2026-06-10 audit, 06-#1): the bare
            // engine defaults diverged — OkHttp ~10 s vs Darwin ~60 s — so a stuck
            // request left every in-flight flag spinning for an engine-dependent
            // eternity. One budget, both platforms.
            if (installTimeouts) {
                install(HttpTimeout) {
                    connectTimeoutMillis = 10_000
                    requestTimeoutMillis = 15_000
                    socketTimeoutMillis = 15_000
                }
            }

            // Idempotent GETs only (docs/11 §2.6): IO failures + 5xx retry twice
            // with exponential backoff, except a proxy's 401 after a successful refresh
            // (each rerun would be one more refresh on our server, #677). Writes
            // (POST/PATCH/DELETE) are NEVER auto-retried here; 401s flow to the Auth plugin untouched. The
            // token-refresh POST's single retry lives in TokenRefresher (#673, #677).
            install(HttpRequestRetry) {
                maxRetries = 2
                retryIf { request, response ->
                    request.method == HttpMethod.Get && response.status.value in 500..599
                }
                retryOnExceptionIf { request, cause ->
                    request.method == HttpMethod.Get && cause !is CancellationException && cause !is ForeignUnauthorizedException
                }
                exponentialDelay()
            }

            // #595: Auth refreshes once per 401. A retry that STILL 401s with the just-refreshed token comes back
            // as a plain 401 and nothing invalidates, stranding every screen on its "session expired" placeholder.
            // Installed before Auth (HttpSend chains `interceptors.reversed()`, so the first-installed send hook is
            // outermost) so it observes the call Auth finally returns; the guard's AuthCircuitBreaker check is what
            // skips the pre-retry 401.
            install(terminalUnauthorizedGuard(tokenRefresher))

            install(Auth) {
                bearer {
                    loadTokens {
                        tokenStore.read()?.let { BearerTokens(it.accessToken, it.refreshToken) }
                    }
                    refreshTokens {
                        // Delegate the round-trip to the shared single-flight TokenRefresher (D2) — do
                        // NOT reimplement 401-retry; the Ktor plugin's request-queue stays. `client` is
                        // `RefreshTokensParams.client` (the shared client); TokenRefresher tags the POST
                        // with the AuthCircuitBreaker attribute (== markAsRefreshTokenRequest) so it does
                        // not recurse, writes the new TokenPair on success, and invalidates when our server refuses.
                        tokenRefresher.refresh(client)?.let { BearerTokens(it.accessToken, it.refreshToken) }
                    }
                }
            }

            if (installLogging) {
                install(Logging) {
                    // Wrap the (possibly test-capturing) logger so coordinate query-param values are
                    // masked in the logged request line, alongside the Authorization-header sanitizer.
                    this.logger = CoordinateMaskingLogger(logger)
                    level = LogLevel.HEADERS
                    sanitizeHeader { header -> header.equals(HttpHeaders.Authorization, ignoreCase = true) }
                }
            }

            defaultRequest {
                url(apiBaseUrl)
            }
        }
    }

    /**
     * A RAW client for the ban-exempt appeal calls (`content-moderation-appeal`): NO `Auth` plugin, so the
     * limited appeal token attached EXPLICITLY by [id.nearyou.app.appeal.AppealApiClient] is sent verbatim.
     * The shared [create] client's bearer plugin would OVERRIDE an explicit `Authorization` header whenever
     * the token store holds a (stale) normal token — wrong for the banned caller, who must send the appeal
     * token. ContentNegotiation + the same cross-platform timeout budgets + (debug) the same
     * Authorization-sanitizing logging; no auth, no refresh, no retry (the submit is a POST). The guest feed
     * (`mobile-guest-browse`) uses it too and also relies on no retry: every read counts against the hourly cap.
     */
    fun createUnauthenticated(
        apiBaseUrl: String,
        engine: HttpClientEngine,
        installLogging: Boolean,
        installTimeouts: Boolean = true,
        logger: Logger = PrintlnLogger,
    ): HttpClient {
        val jsonConfig =
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        return HttpClient(engine) {
            install(ContentNegotiation) {
                json(jsonConfig)
            }
            if (installTimeouts) {
                install(HttpTimeout) {
                    connectTimeoutMillis = 10_000
                    requestTimeoutMillis = 15_000
                    socketTimeoutMillis = 15_000
                }
            }
            if (installLogging) {
                install(Logging) {
                    this.logger = CoordinateMaskingLogger(logger)
                    level = LogLevel.HEADERS
                    sanitizeHeader { header -> header.equals(HttpHeaders.Authorization, ignoreCase = true) }
                }
            }
            defaultRequest {
                url(apiBaseUrl)
            }
        }
    }
}

/**
 * Invalidates the session when the bearer plugin's RETRY (sent with the just-refreshed access token) is still
 * rejected with `401` by our server ([sessionRefusal]). A `401` without our error body comes from a proxy: the
 * session is kept and the request fails as a network error (#677). Returning that `401` instead would strand the
 * screen on its "session expired" placeholder, because every repository reads a returned `401` as terminal.
 *
 * A `401` Auth returns without a retry is a refused refresh, which [TokenRefresher] has already invalidated, or one
 * whose answer it dropped because the session was replaced meanwhile. The refresh POST carries no bearer header; a
 * signed-out request carries none either.
 *
 * `403 account_banned` means the account was suspended or banned while the app was in use: every request would fail
 * without saying why until the access token expires. It starts the refresh that the expiry would have started, whose
 * refusal carries the reason and the appeal token, and ends the session. If that refresh fails, the session stays and
 * the next request tries again. A logout ([EndsSession]) starts none: the user is leaving, whatever the reason.
 */
private fun terminalUnauthorizedGuard(tokenRefresher: TokenRefresher) =
    createClientPlugin("TerminalUnauthorized") {
        on(Send) { request ->
            val call = proceed(request)
            // ponytail: keys on Ktor 3.4's executeWithNewToken tagging its retry with AuthCircuitBreaker; the
            // AuthApiClientTest retry-401 / retry-200 pair fails loudly if a Ktor bump moves that tag. The bearer-header
            // check also keeps the tagged refresh POST out: invalidating from inside the refresh leader would await
            // the leader's own deferred and hang.
            val sentToken = call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
            if (sentToken != null) {
                if (call.response.status == HttpStatusCode.Unauthorized && call.request.attributes.contains(AuthCircuitBreaker)) {
                    if (call.response.sessionRefusal() == null) throw ForeignUnauthorizedException()
                    tokenRefresher.invalidateRejected(sentToken)
                }
                if (call.response.status == HttpStatusCode.Forbidden &&
                    !call.request.attributes.contains(EndsSession) &&
                    call.response.bodyOrNull<BackendErrorBody>()?.error?.code == ACCOUNT_BANNED
                ) {
                    val client = this@createClientPlugin.client
                    try {
                        // Not refused: the ban was lifted meanwhile. The next request must carry the new token.
                        tokenRefresher.refresh(client, onlyIfStored = sentToken)?.let { client.clearCachedBearerTokens() }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        // The caller still gets its 403.
                    }
                }
            }
            call
        }
    }

/** Marks the logout call, which ends the session itself. */
internal val EndsSession = AttributeKey<Unit>("EndsSession")

/** A `401` that did not come from our server, on a request retried after a successful refresh. */
private class ForeignUnauthorizedException : IOException("HTTP 401 after a successful refresh, without our error body")

/**
 * Drops the bearer plugin's cached `BearerTokens` so the next request re-runs `loadTokens` and reads the
 * current pair from the [TokenStore]. The plugin otherwise keeps the first-loaded tokens until its own
 * refresh path runs — stale after a proactive refresh, and a PREVIOUS account's token after a new sign-in.
 */
fun HttpClient.clearCachedBearerTokens() {
    authProviders.filterIsInstance<BearerAuthProvider>().forEach { it.clearToken() }
}
