# mobile-auth-signin Specification

## Purpose
Defines the first end-to-end mobile authentication flow for `:mobile:app` (Android + iOS, Kotlin Multiplatform): "Masuk dengan Google" on `SignInScreen` → the platform Google Sign-In ceremony → exchange of the Google ID token for the backend's RS256 access + refresh pair via `POST /api/v1/auth/signin` → encrypted token persistence (Android DataStore + Tink AEAD; iOS Keychain) → token-gated `RootRouterScreen` routing to Home (or to `mobile-onboarding` while a new account has not finished it), with a shared Ktor `HttpClient` Bearer interceptor handling once-per-request 401-refresh rotation; a new sign-in or sign-up (and a logout) drops that client's cached bearer tokens so no request rides the previous session's token. It specifies the `GoogleSignInClient` and `SecureTokenStore` expect/actual interfaces, the `AuthRepository` backend-status → user-facing-copy mapping, and environment-aware API base URL resolution. This capability is the substrate every downstream authenticated mobile surface depends on (Mobile #4 age gate, Mobile #5 nearby timeline, all Phase 3+ feature screens); the backend `/signin` endpoint shipped 2026-04-20 (`auth-foundation`) but had no mobile caller until this change wired it on both platforms.
## Requirements
### Requirement: SignInScreen renders Google Sign-In entry point

The mobile app SHALL ship a composable `SignInScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`), mapped from the `SignInRoute` `NavKey` by the `entryProvider`, that renders the sign-in surface. The screen SHALL display: (a) the shared 48 dp top bar (`mobile-design-system` § "One 48 dp top bar for every screen") with the brand logo centered, via `painterResource(Res.drawable.logo_brand_{light,dark})` (theme-aware per `isSystemInDarkTheme()`), and below it the headline `stringResource(Res.string.onboarding_nearby_title)` ("Lihat yang terjadi di sekitarmu"), a heading, starting at the left edge of the content and centered in the height above the buttons. The screen renders no "Masuk ke NearYouID" title; the `signin_screen_title` string REMAINS in the `:shared:resources` catalog (retained-in-catalog pattern) but is not rendered by this screen; (b) a primary call-to-action button consumed via `stringResource(Res.string.cta_signin_google)`; (c) a footnote consumed via `stringResource(Res.string.account_separation_disclosure)`; (d) below the footnote, a text button "Pertanyaan umum" that opens `FaqRoute` on top of this screen (`mobile-faq`), so that someone who cannot sign in can still read it. The link SHALL be disabled while a sign-in is in flight, because the result navigates from this screen and needs it on top. The button, the footnote and the link SHALL stand together at the bottom of the screen, in this order; a session notice, an error and the appeal entry, when there are any, stand directly above the button. The content SHALL scroll vertically when it does not fit, so the link stays reachable on a small screen with large text. No hardcoded UI string literals SHALL appear in the screen source.

When the screen sits on top of another entry (opened from the guest home, `mobile-guest-browse`), it SHALL also show the shared `BackNavigationIcon` in the top bar, which pops back to that entry. The other content SHALL NOT move when that control goes away. When it is the only entry (after sign-out, an expired session, or the age-gate exit), no back control is shown. Going back while a sign-in is in flight cancels it. If the session was already stored by then, the guest home hands over to the signed-in app (`mobile-guest-browse` § "The guest home never shows for a stored session"). In the same way, when this screen comes to the top with a session already stored, because the user went back from an age gate whose sign-up had just succeeded, it SHALL hand over to `RootRoute` (`mobile-onboarding` § "Going back just after the account was created").

#### Scenario: Initial render shows the Google Sign-In CTA

- **WHEN** a `commonTest` runs `runComposeUiTest { setContent { NearYouTheme { SignInScreen(...) } } }` against a fresh composition with no in-flight auth state
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.cta_signin_google)` (i.e., "Masuk dengan Google") AND the node is clickable

#### Scenario: Initial render shows the disclosure and no screen title

- **WHEN** `SignInScreen` is composed
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.account_separation_disclosure)` AND contains NO node whose text matches the runtime value of `stringResource(Res.string.signin_screen_title)`

#### Scenario: signin_screen_title is retained in the shared catalog

- **WHEN** inspecting `shared/resources/src/commonMain/composeResources/values/strings.xml` and `SharedStringsCatalogTest`
- **THEN** the `<string name="signin_screen_title">` entry still exists with its shipped value `"Masuk ke NearYouID"` AND the catalog test still references its accessor (removal from the rendered surface does not remove the string from the catalog)

#### Scenario: No hardcoded UI strings in SignInScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)` (Compose Multiplatform Resources accessor); zero literal string arguments appear in such call sites

#### Scenario: SignInScreen brand logo swaps on system-theme change at recomposition

- **GIVEN** `SignInScreen` is composed in light mode (`isSystemInDarkTheme() == false`) — the rendered brand logo node uses `Res.drawable.logo_brand_light`
- **WHEN** the system theme is toggled to dark mode AND the screen is recomposed
- **THEN** the rendered brand logo node uses `Res.drawable.logo_brand_dark` (no crash, no stale-logo retention); recomposition is triggered automatically because `isSystemInDarkTheme()` is observable Compose state

#### Scenario: Back control when opened from the guest home

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]`
- **WHEN** the user taps the back control
- **THEN** `SignInRoute` is popped and the guest home is shown

#### Scenario: Recreating the screen during a sign-in does not interrupt it

- **GIVEN** a sign-in that has stored its session but has not finished
- **WHEN** the screen is recreated (rotation, theme or font-size change)
- **THEN** the sign-in screen stays, AND when the sign-in finishes it navigates as usual

#### Scenario: No back control as the only entry

- **GIVEN** the back stack `[SignInRoute]`
- **THEN** no back control is rendered

#### Scenario: The FAQ opens from the sign-in screen

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]`
- **WHEN** the user taps "Pertanyaan umum"
- **THEN** `FaqRoute` is on top of `SignInRoute`

#### Scenario: The FAQ link is disabled during a sign-in

- **GIVEN** a sign-in in flight
- **WHEN** the user taps "Pertanyaan umum"
- **THEN** nothing is pushed, and the link works again once the sign-in has ended without navigating

#### Scenario: The FAQ link stays reachable on a small screen

- **GIVEN** a 568 × 320 dp (landscape) window at font scale 2 with the session-expired notice shown
- **WHEN** the user scrolls to "Pertanyaan umum"
- **THEN** the whole link is displayed and opens `FaqRoute`

#### Scenario: Headline above, buttons at the bottom

- **GIVEN** a 411 × 914 dp screen at font scale 1.0 and no notice or error
- **WHEN** `SignInScreen` is shown
- **THEN** the headline is completely above "Masuk dengan Google" AND the FAQ link ends less than 48 dp above the bottom of the screen AND nothing scrolls

#### Scenario: An error stands above the button

- **WHEN** a sign-in ends without a network connection
- **THEN** the error is shown between the headline and the button AND the button reads "Coba lagi"

### Requirement: Google Sign-In ceremony via expect/actual GoogleSignInClient

The mobile app SHALL declare `expect class GoogleSignInClient { suspend fun signIn(): GoogleSignInResult }` in commonMain (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/auth/GoogleSignInClient.kt`) with a sealed result type:

```kotlin
sealed interface GoogleSignInResult {
    data class Success(
        val idToken: String,
        val displayName: String?,
        val email: String?,
    ) : GoogleSignInResult
    data object UserCancelled : GoogleSignInResult
    data class Failed(val message: String) : GoogleSignInResult
}
```

The `androidMain` actual SHALL implement the ceremony via the **Credential Manager API** (`androidx.credentials.CredentialManager` + the `com.google.android.libraries.identity.googleid:googleid` `GetGoogleIdOption` helper); it MUST NOT use the deprecated `com.google.android.gms.auth.api.signin.GoogleSignInClient`. The `iosMain` actual SHALL implement the ceremony via the **Google Sign-In iOS SDK** (`GoogleSignIn` Pod integrated via CocoaPods, calling `GIDSignIn.sharedInstance.signIn(withPresenting:)`); it MUST NOT use a webview-based OAuth flow.

Both actuals SHALL be coroutine-suspending wrappers (via `suspendCancellableCoroutine` or `withContext(Dispatchers.Main) { ... }` as appropriate) returning a `GoogleSignInResult` from the platform-specific callback/completion-handler shape.

#### Scenario: GoogleSignInClient interface is declared in commonMain

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/auth/GoogleSignInClient.kt`
- **THEN** the file declares `expect class GoogleSignInClient` with a `suspend fun signIn(): GoogleSignInResult` member; the sealed result type `GoogleSignInResult` is also declared with the three documented variants

#### Scenario: Android actual uses Credential Manager

- **WHEN** inspecting `mobile/app/src/androidMain/kotlin/id/nearyou/app/auth/GoogleSignInClient.kt` (or equivalent `androidMain` path)
- **THEN** the actual class implementation contains references to `androidx.credentials.CredentialManager` AND `com.google.android.libraries.identity.googleid.GetGoogleIdOption` (the modern Credential Manager + GoogleID helper path); the file contains NO references to `com.google.android.gms.auth.api.signin.GoogleSignInClient` or `GoogleSignInOptions` (the deprecated legacy path)

#### Scenario: iOS actual uses GoogleSignIn SDK

- **WHEN** inspecting `mobile/app/src/iosMain/kotlin/id/nearyou/app/auth/GoogleSignInClient.kt` (or equivalent `iosMain` path)
- **THEN** the actual class implementation contains references to `cocoapods.GoogleSignIn` (or the equivalent KMP cinterop binding for the GoogleSignIn iOS SDK); the file contains NO references to `WKWebView` / `SFSafariViewController` (webview-based OAuth fallback paths)

#### Scenario: User-cancellation produces UserCancelled, not Failed

- **GIVEN** a commonTest-friendly stub `GoogleSignInClient` impl that simulates the user dismissing the Google Sign-In sheet
- **WHEN** the suspending `signIn()` call returns
- **THEN** the returned value is `GoogleSignInResult.UserCancelled` (the singleton `data object`), NOT `GoogleSignInResult.Failed(...)` (cancellation is not an error)

#### Scenario: iOS URL handler verifies GIDSignIn.handle(url) Bool return value

- **WHEN** inspecting `iosApp/iosApp/iOSApp.swift` (or the equivalent SwiftUI / `AppDelegate` URL handler hook)
- **THEN** the OAuth callback handler invokes `GIDSignIn.sharedInstance.handle(url)` AND captures + returns its `Bool` return value (in `application(_:open:options:)` form) OR uses the SwiftUI `.onOpenURL { url in let handled = GIDSignIn.sharedInstance.handle(url); ... }` pattern that branches on `handled`; the handler MUST NOT discard the return value (a `false` return signals the URL was NOT a GoogleSignIn callback and SHOULD be propagated to subsequent URL handlers — silently swallowing `false` would mask a future URL-scheme misconfiguration)

#### Scenario: iOS Info.plist CFBundleURLTypes uses reversedClientId scheme

- **WHEN** inspecting `iosApp/iosApp/Info.plist`
- **THEN** the file contains a `CFBundleURLTypes` array entry whose `CFBundleURLSchemes` value matches the `REVERSED_CLIENT_ID` from the staging (or production) `GoogleService-Info.plist` — a string of shape `com.googleusercontent.apps.<NNN>-<XYZ>` (bundle-ID-derived, not an arbitrary custom scheme); arbitrary custom schemes (e.g., `nearyou-auth://`) MUST NOT be registered for the Google Sign-In callback path

### Requirement: SecureTokenStore persists tokens at rest with platform-specific encryption

The mobile app SHALL declare `expect class SecureTokenStore { suspend fun read(): TokenPair?; suspend fun write(tokens: TokenPair); suspend fun clear() }` in commonMain (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt`) where `TokenPair` is `data class TokenPair(val accessToken: String, val refreshToken: String, val accessExpiresAtEpochMillis: Long)`.

The `androidMain` actual SHALL persist `TokenPair` via **Preferences DataStore + Tink AEAD encryption** with the keyset wrapped by Android Keystore. It MUST NOT use the deprecated `androidx.security.crypto.EncryptedSharedPreferences` (deprecated as of `androidx.security:security-crypto:1.1.0-alpha07` per the official [Android Developers reference](https://developer.android.com/reference/androidx/security/crypto/EncryptedSharedPreferences)).

The `iosMain` actual SHALL persist `TokenPair` via **Keychain Services** (Security framework — `SecItemAdd` / `SecItemUpdate` / `SecItemCopyMatching` / `SecItemDelete`) with accessibility attribute `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` (token usable after device unlock, NOT synced via iCloud Keychain, NOT survivable across device transfer).

Round-trip integrity MUST hold: `write(tokens)` followed by `read()` (potentially after process restart) MUST return a `TokenPair` equal to the written one; `clear()` followed by `read()` MUST return `null`.

#### Scenario: SecureTokenStore expect interface is declared in commonMain

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt`
- **THEN** the file declares `expect class SecureTokenStore` with `read()`, `write(tokens)`, and `clear()` suspend members AND the `TokenPair` data class with the three documented fields

#### Scenario: Android actual uses DataStore + Tink, NOT EncryptedSharedPreferences

- **WHEN** inspecting `mobile/app/src/androidMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt` (or equivalent `androidMain` path)
- **THEN** the actual class implementation contains references to `androidx.datastore.preferences.core.preferencesDataStore` (or equivalent DataStore API) AND `com.google.crypto.tink.aead.Aead` (or `AesGcmKeyManager`) AND `com.google.crypto.tink.integration.android.AndroidKeysetManager`; the file contains NO references to `androidx.security.crypto.EncryptedSharedPreferences` or `androidx.security.crypto.MasterKey` (the deprecated path)

#### Scenario: iOS actual uses Keychain Services with appropriate accessibility

- **WHEN** inspecting `mobile/app/src/iosMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt` (or equivalent `iosMain` path)
- **THEN** the actual class implementation contains references to `SecItemAdd` / `SecItemCopyMatching` AND uses `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` (NOT `kSecAttrAccessibleAlways` which would weaken security, NOT `kSecAttrAccessibleAfterFirstUnlock` without the `ThisDeviceOnly` suffix which would sync via iCloud Keychain)

#### Scenario: Android Tink keyset is constructed with Android Keystore master key URI, no user-authentication-required flag

- **WHEN** inspecting `mobile/app/src/androidMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt`
- **THEN** the `AndroidKeysetManager.Builder()` invocation specifies `.withMasterKeyUri("android-keystore://nearyou_auth_tokens_master_key")` (or the equivalent constant referencing the master-key alias) AND does NOT invoke `.withMasterKey(... setUserAuthenticationRequired(true) ...)` (which would lock the keyset behind a biometric / lockscreen unlock and break the post-reboot routing path described in the `RootRouterScreen` requirement)

#### Scenario: iOS Keychain item is single-bundle-scoped, no kSecAttrAccessGroup set

- **WHEN** inspecting `mobile/app/src/iosMain/kotlin/id/nearyou/app/auth/SecureTokenStore.kt`
- **THEN** the `SecItemAdd` query dictionary contains NO `kSecAttrAccessGroup` key (or sets it explicitly to the app's own bundle identifier prefix); a future watch-app or shared-app-group target SHALL NOT be able to read refresh tokens written by this app via the default keychain access group

#### Scenario: write-then-read round-trip preserves the TokenPair

- **GIVEN** a `SecureTokenStore` instance in a test environment
- **WHEN** `write(TokenPair("at-X", "rt-Y", 1234567890L))` is invoked AND a subsequent `read()` is invoked
- **THEN** the returned `TokenPair` equals `TokenPair("at-X", "rt-Y", 1234567890L)` field-by-field

#### Scenario: clear-then-read returns null

- **GIVEN** a `SecureTokenStore` instance containing a previously-written `TokenPair`
- **WHEN** `clear()` is invoked AND a subsequent `read()` is invoked
- **THEN** the returned value is `null`

### Requirement: Ktor HTTP client attaches Bearer token and handles 401 refresh

The mobile app SHALL construct a single `HttpClient` in `:mobile:app` commonMain (registered in the Koin `mobileModule`) configured with:

- The platform engine (`OkHttp` engine in `androidMain`, `Darwin` engine in `iosMain`).
- `ContentNegotiation` plugin with `Json { ignoreUnknownKeys = true }`.
- `DefaultRequest` plugin setting `url(apiBaseUrl)` from the `expect val apiBaseUrl: String` per Requirement: Environment-aware API base URL.
- `Auth` plugin with a `bearer { ... }` provider whose `loadTokens { ... }` reads from `SecureTokenStore` and whose `refreshTokens { ... }` invokes `POST /api/v1/auth/refresh` to obtain a new `BearerTokens(accessToken, refreshToken)` pair from the backend, through `TokenRefresher`'s single-flight. Only our own server's refusal ends the session (#677). A refusal is a `401` or `403` whose body is the server's JSON error body with an `error.code` that is a non-empty JSON string (a number is never read as text): today `refresh_token_invalid`, `token_reuse_detected`, `token_revoked` or `account_banned`, and also a code this app version does not know. Where this or another capability says that the refresh fails or answers `401`, or that a retried request answers `401` after a successful refresh, and the session ends, it means an answer with this error body. A refusal, or a missing stored refresh token, invalidates the session, and then `refreshTokens` MUST return `null` so the Ktor `Auth` plugin surfaces a terminal `401` to the caller. A `429` throws without a retry and keeps the stored `TokenPair`. Every other failure SHALL be retried once, immediately, with the same refresh token: a failure in transit (an I/O failure, including the request timeout), a `5xx`, a `3xx`, any other `4xx` (`400 invalid_request` included), and a `401` or `403` without that error body (an empty body, HTML, JSON without `error.code`, or a `code` that is not a non-empty string), which comes from a proxy in front of our server; and a `2xx` whose body is not a token pair. The retry is immediate because the server may already have rotated the token (#673): it accepts that replay only inside its 30 s overlap window, while a later replay is reuse detection, which revokes the whole token family. If the retry also fails that way, the refresh throws and the stored `TokenPair` is kept, so a later request or app resume refreshes again. A logout or a new sign-in does not wait for a refresh in flight, so the refresh SHALL drop its answer, and return `null` without writing or invalidating, when the store no longer holds the refresh token that it sent. The thrown failure SHALL carry the HTTP status only, never the response body or a decoding error that quotes it.
- `Logging` plugin — debug-build-gated (never installed in production builds) with `LogLevel.HEADERS` (NEVER `LogLevel.ALL`, which would log request bodies including the raw refresh-token body of `POST /api/v1/auth/refresh`) AND mandatory `sanitizeHeader { it.equals(HttpHeaders.Authorization, ignoreCase = true) }` per Decision 4. If the build is a release build, the Logging plugin is NOT installed at all (the spec scenario asserts behavior conditional on the plugin being installed).

The Ktor `Auth { bearer { ... } }` plugin's built-in request-queuing-during-refresh behavior is the canonical mechanism — handlers MUST NOT reimplement custom 401-retry logic.

A `401` on the plugin's retry of a request (the retry carries the just-refreshed access token, so the refresh succeeded but the server still rejects the new token — e.g. the user was deleted or `token_version` was bumped between the refresh and the retry) is ALSO terminal when it carries the server's error body, by the same test as a refused refresh. Without that body it comes from a proxy: the shared `HttpClient` SHALL then keep the session and fail the request with an I/O failure, and SHALL NOT hand the caller the `401`, which repositories read as a terminal one (#677). `HttpRequestRetry` SHALL NOT rerun that request: each rerun would be one more successful refresh, which rotates the token on our server. On a terminal one, the shared `HttpClient` SHALL invalidate the session through the same `SessionInvalidator.invalidate()` path a failed refresh takes: the whole `TokenPair` is cleared, the crash-reporter user is cleared, and the re-route signal fires (so `SessionExpiryEffect` captures the return destination, shows the session-expired notice and unbinds the billing identity). This rule SHALL live once, in the shared client (a client plugin wrapping the `Auth` plugin's send), so it covers every caller; it SHALL go through `TokenRefresher`'s single-flight (`invalidateRejected(accessToken)`), which waits for an in-flight refresh and invalidates only if the token store still holds the rejected access token. Concurrent rejected retries therefore invalidate exactly once, and a rejected retry for an access token that a newer refresh or sign-in has already superseded never ends the newer session. A `401` that the plugin returns without a retry (a refused refresh, already invalidated by `TokenRefresher`; a refresh whose answer it dropped because the session was replaced meanwhile; or a request that carried no access token) is not re-invalidated by this rule. Repositories and screens MUST NOT call `SessionInvalidator.invalidate()` on a `401` themselves; they only map the terminal `401` to their session-redirect state.

#### Scenario: HttpClient is constructed in commonMain Koin module

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/di/MobileModule.kt` (or equivalent commonMain DI registration file)
- **THEN** the Koin module's bindings include a `single<HttpClient> { ... }` registration; the construction uses an `HttpClient(engine) { ... }` invocation where `engine` is resolved per platform via expect/actual or factory injection

#### Scenario: Auth bearer plugin is configured with loadTokens + refreshTokens

- **WHEN** inspecting the `HttpClient` construction code
- **THEN** the configuration block contains an `install(Auth) { bearer { ... } }` invocation; the `bearer` block declares both `loadTokens { ... }` (returning a `BearerTokens?` derived from `SecureTokenStore.read()`) AND `refreshTokens { ... }` (invoking `POST /api/v1/auth/refresh` and returning a fresh `BearerTokens?`)

#### Scenario: Successful request attaches Bearer token from store

- **GIVEN** a `SecureTokenStore` containing `TokenPair("at-X", "rt-Y", <future-epoch>)` AND a Ktor MockEngine-backed `HttpClient` matching the production configuration
- **WHEN** a request is issued via `client.get("/api/v1/posts")`
- **THEN** the captured outbound request's `Authorization` header equals `"Bearer at-X"`

#### Scenario: 401 response triggers refresh and retry with new token

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to the first request and 200 to the retried request
- **WHEN** a request is issued via `client.get("/api/v1/posts")`
- **THEN** the engine first observes a request with `Authorization: Bearer at-stale` (the stale token) AND then observes a `POST /api/v1/auth/refresh` call carrying `rt-Y` AND finally observes the retried `GET /api/v1/posts` with the freshly-issued access token; the final response status returned to the caller is 200 AND `SessionInvalidator.invalidate()` is not called (the session stays signed in)

#### Scenario: Refresh failure produces terminal 401 + store cleared by AuthRepository

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-revoked", <past-epoch>)` AND the MockEngine responds 401 to the first request AND responds 401 with the server's error body, code `token_reuse_detected` (per the `auth-session` spec), to the subsequent refresh call
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401, AND `TokenRefresher` has invoked `SessionInvalidator.invalidate()`, which clears the store (BOTH access token AND refresh token AND expiration timestamp — not just the access token) AND signals `SessionExpiryEffect` to re-route to `SignInScreen`; the invalidation runs exactly once (the post-refresh guard adds no second invalidation for the same `401`)

#### Scenario: A refresh lost in transit is retried once inside the overlap window

- **GIVEN** `SecureTokenStore` contains a `TokenPair` whose refresh token is `rt-1` AND the server rotates `rt-1` but answers after the client's 15 s request timeout (a Cloud Run cold start)
- **WHEN** two overlapping callers refresh AND a third refresh runs 22 minutes later
- **THEN** the single-flight retries the `POST /api/v1/auth/refresh` once with `rt-1`, the moment the timeout fires (two POSTs in all, not one per caller), inside the server's 30 s overlap window, AND both callers receive the retried pair AND the refresh 22 minutes later is accepted AND the token family is never revoked AND `SessionInvalidator.invalidate()` is not called

#### Scenario: A refresh that fails twice keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND every `POST /api/v1/auth/refresh` fails in transit (or answers a `5xx`)
- **WHEN** a refresh runs
- **THEN** exactly two `POST /api/v1/auth/refresh` calls are observed (one retry, no retry loop) AND the refresh throws AND the store still holds `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND `SessionInvalidator.invalidate()` is not called

#### Scenario: A 5xx on the refresh is retried, not a sign-out

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the first `POST /api/v1/auth/refresh` answers `503` AND the second answers 200 with a fresh pair
- **WHEN** a refresh runs
- **THEN** the fresh pair is returned and written to the store AND `SessionInvalidator.invalidate()` is not called

#### Scenario: Each refusal code from our server ends the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`
- **WHEN** a refresh runs and `POST /api/v1/auth/refresh` answers with the server's error body and one of: `401 refresh_token_invalid`, `401 token_reuse_detected`, `401 token_revoked`, `403 account_banned`
- **THEN** exactly one `POST /api/v1/auth/refresh` call is observed AND the refresh returns `null` AND `SessionInvalidator.invalidate()` runs exactly once AND the store is empty

#### Scenario: A refusal with a code the app does not know ends the session

- **GIVEN** `SecureTokenStore` contains a `TokenPair`
- **WHEN** a refresh runs and `POST /api/v1/auth/refresh` answers `401` or `403` with the server's error body and a code this app version does not know
- **THEN** `SessionInvalidator.invalidate()` runs exactly once AND the store is empty (the user is not left with a dead token and a permanent network error)

#### Scenario: An answer that is not our server's refusal keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`
- **WHEN** a refresh runs and every `POST /api/v1/auth/refresh` answers with one of: a `403` or `401` with an HTML body; a `401` with an empty body; a `403` whose JSON has no `error` object (Cloudflare's format); a `401` whose `error` object has no `code`; a `403` with exactly `{"error":{"code":403,"message":"..."}}` (Google's format, a numeric code); a `401` whose `error.code` is an empty string; a `404`; a `405`; a `408`; a `302`; `400 invalid_request`, `413 payload_too_large` or `500 internal_error` with the server's error body; a `200` with an HTML body
- **THEN** exactly two `POST /api/v1/auth/refresh` calls are observed (one retry, no retry loop) AND the refresh throws an I/O failure AND the store still holds `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND `SessionInvalidator.invalidate()` is not called

#### Scenario: Every caller of one refresh keeps the session on a proxy's 403

- **GIVEN** `SecureTokenStore` contains a `TokenPair` AND every `POST /api/v1/auth/refresh` answers `403` with an HTML body
- **WHEN** two callers of `TokenRefresher.refresh` overlap
- **THEN** both observe the same failure AND exactly two `POST /api/v1/auth/refresh` calls are observed in all AND the store still holds the pair

#### Scenario: The app recovers after a proxy's 403 on the refresh

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`, every request carrying `at-stale` gets `401`, and `POST /api/v1/auth/refresh` first answers `403` with an HTML body, later `200` with a fresh pair
- **WHEN** a request is issued through the shared `HttpClient` while the `403` lasts, and the same request is issued again after it stops
- **THEN** the first request fails as a network error and the session is kept AND the second request refreshes with `rt-Y` and gets its `200`

#### Scenario: A proxy's 401 on the retry after a successful refresh keeps the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to every `GET /api/v1/posts`, with an HTML body once the request carries a refreshed token, AND responds 200 with a fresh pair to `POST /api/v1/auth/refresh`
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the request fails with an I/O failure (never a `401` handed to the caller) AND exactly one `POST /api/v1/auth/refresh` call is observed AND `SessionInvalidator.invalidate()` is not called AND the store holds the refreshed pair

#### Scenario: A failed refresh does not quote the response body

- **GIVEN** `POST /api/v1/auth/refresh` answers `200` with JSON that holds token values but does not decode to a token pair
- **WHEN** a refresh runs
- **THEN** neither the message of the thrown failure nor that of any of its causes contains a token value

#### Scenario: Logout works while the refresh keeps failing

- **GIVEN** `SecureTokenStore` contains a `TokenPair` whose access token gets `401`, AND every `POST /api/v1/auth/refresh` answers `403` with an HTML body
- **WHEN** the user confirms "Keluar" in the settings
- **THEN** the token store is cleared and the logged-out state is raised, although the server's logout call never succeeded

#### Scenario: A refresh answer after a logout does not sign the user back in

- **GIVEN** a refresh is in flight
- **WHEN** the user logs out and the refresh then answers `200` with a new pair
- **THEN** the token store stays empty

#### Scenario: A refusal of an old token does not end a new session

- **GIVEN** a refresh is in flight
- **WHEN** the user logs out, signs in again, and the refresh of the old token is then refused
- **THEN** the new `TokenPair` is kept AND the session is not invalidated

#### Scenario: Concurrent 401s during in-flight refresh queue and retry once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests in-flight (`GET /api/v1/posts`, `GET /api/v1/timeline`, `GET /api/v1/profile`); the MockEngine responds 401 to all three on first attempt AND responds 200 to `POST /api/v1/auth/refresh` (returning fresh tokens) AND responds 200 to each retry
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed (NOT three) AND all three original requests retry with the new access token AND all three final responses are 200 AND the session is not invalidated

#### Scenario: A 401 on the retry after a successful refresh invalidates the session

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)` AND the MockEngine responds 401 to `GET /api/v1/posts` carrying `at-stale`, responds 200 to `POST /api/v1/auth/refresh` with `TokenPair("at-new", "rt-new", …)`, AND responds 401 with the server's error body to the retried `GET /api/v1/posts` carrying `at-new`
- **WHEN** the request is issued via the shared `HttpClient`
- **THEN** the caller receives the terminal 401 AND `SessionInvalidator.invalidate()` runs exactly once: the token store is cleared (both tokens and the expiry) AND exactly one re-route signal is emitted on `sessionExpired`

#### Scenario: Concurrent requests rejected after one successful refresh invalidate the session once

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-stale", "rt-Y", <past-epoch>)`; three concurrent requests are in flight; the MockEngine responds 401 to every request on its first attempt, 200 to `POST /api/v1/auth/refresh`, AND 401 with the server's error body to every retry carrying the fresh access token
- **WHEN** the three requests are issued in parallel via the `HttpClient`
- **THEN** exactly ONE `POST /api/v1/auth/refresh` call is observed AND all three callers receive 401 AND the token store is cleared exactly once AND exactly one re-route signal is emitted

#### Scenario: A rejected retry for a superseded access token does not end the newer session

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 and the server's error body AND, by the time the 401 arrives, the token store already holds a different pair (a newer refresh or a new sign-in replaced `at-new`)
- **WHEN** the shared client handles the rejected retry
- **THEN** `SessionInvalidator.invalidate()` is not called AND the token store still holds the newer pair

#### Scenario: A rejected retry while another refresh is in flight defers to that refresh

- **GIVEN** a request's retry carrying `at-new` is rejected with 401 and the server's error body while another `TokenRefresher.refresh` is in flight
- **WHEN** the shared client asks `TokenRefresher` to invalidate for `at-new`
- **THEN** it first awaits the in-flight refresh; if that refresh rotates the pair, the session is NOT invalidated (the new token supersedes `at-new`); if that refresh fails with a transport error and the store still holds `at-new`, the session IS invalidated

#### Scenario: A screen whose read is rejected after a successful refresh re-routes to SignInScreen

- **GIVEN** `SessionExpiryEffect` composed over a back stack whose top is `HomeRoute` hosting the Following timeline, AND the real Following repository on a shared `HttpClient` whose MockEngine answers the feed 401, the refresh 200, and the retried feed 401 with the server's error body
- **WHEN** the Following timeline loads
- **THEN** the back stack becomes `[SignInRoute]` AND the token store is cleared AND the captured return destination is `HomeRoute` AND the sign-in is marked involuntary (the session-expired notice) — the screen does not stay on its redirect placeholder

#### Scenario: Only the shared auth layer invalidates the session

- **WHEN** scanning every `:mobile:app` main source set, flavor source sets included (comments stripped)
- **THEN** `SessionInvalidator.invalidate()` is called or referenced only from `auth/TokenRefresher.kt` — no repository, ViewModel, screen or debug activity invalidates the session on its own

#### Scenario: Authorization header is sanitized in Ktor Logging plugin output

- **WHEN** inspecting the `HttpClient` construction code in `HttpClientFactory.kt`
- **THEN** the `install(Logging) { ... }` block (if present) sets `level = LogLevel.HEADERS` (NOT `LogLevel.ALL`, which would log request bodies including the raw refresh-token body of `POST /api/v1/auth/refresh`) AND configures `sanitizeHeader { header -> header.equals(HttpHeaders.Authorization, ignoreCase = true) }` (per Ktor 3's `sanitizeHeader` API) so that emitted log lines display `Authorization: ***` rather than `Authorization: Bearer <token>`; the Logging plugin install MUST be gated by a debug-build check so production builds do not install it at all

#### Scenario: App-backgrounded during in-flight /signin produces NetworkError on resumption

- **GIVEN** `AuthRepository.signInWithGoogle()` is in-flight after a successful `GoogleSignInClient.signIn()` AND the `POST /api/v1/auth/signin` call has been dispatched but no response has arrived
- **WHEN** the host app is backgrounded (Android process death or iOS scene phase change suspending the coroutine scope) AND subsequently resumed
- **THEN** the `AuthRepository.signInWithGoogle()` flow either (a) was cancelled by structured-concurrency on background-out and emits `SignInOutcome.Cancelled` on resumption (re-render to initial CTA-visible state, NO error banner), OR (b) on iOS where URLSession may complete in the background, the call resumes and emits the appropriate outcome per the actual backend response; in BOTH cases the user is never left on a permanent "Sedang masuk…" splash without a path forward

### Requirement: Environment-aware API base URL via expect/actual config

The mobile app SHALL declare `expect val apiBaseUrl: String` in commonMain (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/config/ApiBaseUrl.kt`). The Android actual SHALL read from a generated `BuildConfig.API_BASE_URL` field injected per gradle product flavor (`dev` / `staging` / `production`). The iOS actual SHALL read from `NSBundle.mainBundle.objectForInfoDictionaryKey("ApiBaseUrl")` driven by an xcconfig variable per scheme.

The `dev` flavor's URL field SHALL be `"http://10.0.2.2:8080"` (Android emulator host loopback) OR an equivalent local-development URL. The `staging` flavor's URL field SHALL be `"https://api-staging.nearyou.id"` (per [`openspec/project.md`](../../project.md) § Environments). The `production` flavor's URL field SHALL be a deliberately-broken placeholder value (e.g., `"https://api.nearyou.id.PLACEHOLDER"`) so a misconfigured production build fails fast; a future change replaces the placeholder when production infra is provisioned.

For the iOS per-environment resolution to be reproducible from the repository (and not depend on uncommitted local `xcuserdata`), the Xcode project SHALL commit an **environment × build-type build-configuration matrix** (the exact set per the `mobile-ios-build-config-matrix` `design.md` Decision 1 — the shipped set is `Dev Debug` / `Staging Debug` / `Prod Debug` / `Prod Release`). Each configuration SHALL base off (or `#include`) its environment xcconfig (`Dev.xcconfig` / `Staging.xcconfig` / `Production.xcconfig`) so its `PRODUCT_BUNDLE_IDENTIFIER`, `APP_API_BASE_URL`, and `ASSETCATALOG_COMPILER_APPICON_NAME` resolve from that xcconfig; a `Production`-environment configuration SHALL resolve `id.nearyou.app` + the placeholder production API + `AppIcon` (cobalt). For each committed configuration there SHALL be a committed shared scheme under `iosApp/iosApp.xcodeproj/xcshareddata/xcschemes/` that builds it. The per-configuration **CocoaPods base** SHALL be wired (via an `iosApp/Podfile` `project ... '<Config>' => :debug|:release` mapping so `pod install` generates a `Pods-iosApp.<config>.xcconfig` per configuration) so a real build links the correct (debug- or release-typed) Pods for each configuration. No `ASSETCATALOG_COMPILER_APPICON_NAME` hardcode SHALL remain in `project.pbxproj` (the launcher icon resolves from each configuration's xcconfig). (This requirement previously committed only a single `Staging` build configuration + scheme via `mobile-env-launcher-icons`; this change completes the matrix + the dedicated production resolution + the per-config Pods wiring.)

#### Scenario: apiBaseUrl is declared in commonMain config package

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/config/ApiBaseUrl.kt`
- **THEN** the file declares `expect val apiBaseUrl: String`

#### Scenario: Android flavors inject API_BASE_URL BuildConfig field

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the `android { ... productFlavors { ... } }` block declares `dev`, `staging`, AND `production` flavors; each flavor sets `buildConfigField("String", "API_BASE_URL", "\"<env-specific-url>\"")` with the respective URL per the convention above; the staging flavor's URL equals `"https://api-staging.nearyou.id"` AND the production flavor's URL contains the substring `PLACEHOLDER`

#### Scenario: iOS xcconfig drives Info.plist injection

- **WHEN** inspecting `iosApp/iosApp/Configuration/Staging.xcconfig` (or equivalent path)
- **THEN** the file declares an `APP_API_BASE_URL = https://api-staging.nearyou.id` assignment; the `Info.plist` source contains an `ApiBaseUrl` key with value `${APP_API_BASE_URL}` (or equivalent xcconfig substitution); the production xcconfig declares the placeholder URL

#### Scenario: iOS env build configurations and shared schemes are committed for the matrix

- **WHEN** inspecting `iosApp/iosApp.xcodeproj/project.pbxproj` and `iosApp/iosApp.xcodeproj/xcshareddata/xcschemes/`
- **THEN** the env × build-type build configurations from `design.md` Decision 1 exist (covering at least a staging-environment configuration AND a production-environment configuration), each with a committed shared `.xcscheme` that builds it; `xcodebuild -list` shows every matrix configuration + its scheme; the staging-environment build resolves `PRODUCT_BUNDLE_IDENTIFIER = id.nearyou.app.staging` + `https://api-staging.nearyou.id`, and the production-environment build resolves `PRODUCT_BUNDLE_IDENTIFIER = id.nearyou.app` + the placeholder production API — making both reproducible from a fresh checkout without local `xcuserdata`

#### Scenario: No ASSETCATALOG_COMPILER_APPICON_NAME hardcode remains in pbxproj

- **WHEN** grepping `iosApp/iosApp.xcodeproj/project.pbxproj` for `ASSETCATALOG_COMPILER_APPICON_NAME`
- **THEN** there is NO `ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon` (or any value) assignment in the target `buildSettings` — the launcher icon resolves only from each configuration's xcconfig (`Production.xcconfig` → `AppIcon`, `Staging.xcconfig` → `AppIcon-Staging`, `Dev.xcconfig` → `AppIcon-Dev`)

#### Scenario: Per-configuration CocoaPods base is wired so a real build links

- **WHEN** inspecting `iosApp/Podfile` and running `pod install` (via `dev/scripts/ios-pod-install.sh`) then `xcodebuild build` for a debug-typed AND a release-typed matrix configuration
- **THEN** the `Podfile` declares a `project ... '<Config>' => :debug|:release` mapping for every matrix configuration; `pod install` generates a `Pods-iosApp.<config>.xcconfig` per configuration (debug-typed → the debug Pods variant, release-typed → the release Pods variant); and `xcodebuild build` of both configurations succeeds (the framework / Pods link), proving the per-config Pods base resolves correctly

### Requirement: Sign-in API call uses canonical unified-provider endpoint

The mobile app SHALL invoke `POST /api/v1/auth/signin` (the canonical unified-provider endpoint per [`openspec/specs/auth-signin/spec.md`](../../../auth-signin/spec.md) Requirement: Sign-in endpoint contract) with request body `{ "provider": "google", "id_token": <google-id-token> }`. It MUST NOT invoke a per-provider sub-path such as `/api/v1/auth/signin/google` (the menu's casual shorthand in `openspec/project.md` § Mobile + Admin Scaffolding Priority does NOT match the canonical endpoint). The `device_fingerprint_hash` body field SHALL be omitted in Mobile #3 per Decision 9 (attestation deferred; field is optional per the auth-signin spec).

#### Scenario: Sign-in API call targets the canonical endpoint path

- **GIVEN** a Ktor MockEngine that captures outbound requests
- **WHEN** the `AuthRepository.signInWithGoogle("test-google-id-token")` flow runs
- **THEN** the captured outbound request's URL path equals `/api/v1/auth/signin` (NOT `/api/v1/auth/signin/google`) AND the request method is `POST`

#### Scenario: Sign-in API request body shape matches the canonical contract

- **WHEN** `AuthRepository.signInWithGoogle("test-google-id-token")` makes the API call
- **THEN** the captured outbound request body parses as JSON containing exactly `provider = "google"` AND `id_token = "test-google-id-token"` AND no `device_fingerprint_hash` key (the field is omitted in Mobile #3)

### Requirement: Backend error codes are mapped to user-facing copy with no fallthrough

The `AuthRepository` SHALL map each result from the sign-in flow to a specific UI state per Decision 7's table:

- **HTTP 200 (backend `/signin` success)**: persist `TokenPair` via `SecureTokenStore.write(...)` AND emit a navigation event routing to `HomeRoute` (the authenticated `HomeScreen`) via `backStack.replaceAll(HomeRoute)`.
- **HTTP 404 with `error = "user_not_found"`**: this is NOT an error — it is the "no account exists yet for this verified Google identity" signal. Set the in-memory `PendingSignupIdentity` holder to the verified Google identity (the `id_token` from the `GoogleSignInResult.Success` that produced this `404`) AND emit a navigation event appending `AgeGateRoute` to the back stack — the identity is read from the holder by the signup flow (per the `mobile-age-gate` capability), NOT carried as a route parameter (which would write it into the serialized back stack on iOS — see `mobile-age-gate` § "The verified id_token is never written to the serialized back stack"), so the signup flow reuses it without a second Google ceremony. Do NOT emit an on-`SignInScreen` error banner for `404`. A `404` SHALL also clear any appeal token held from an earlier banned attempt (a re-check from a banned sub-state can find the account deleted meanwhile). The `signin_error_no_account` string is no longer rendered on this path (retired in place; its removal/repurpose for a narrow network-edge fallback is an implementation-time decision per design Open Questions). This replaces the temporary Mobile #3 behavior ("show `signin_error_no_account` banner, remain on `SignInScreen`") and resolves the earlier follow-up `mobile-auth-signin-404-route-to-age-gate`.
- **HTTP 403 with `error = "account_banned"`**: the 403 body carries a `suspended_until` field (per `auth-signin`: an ISO-8601 timestamp for a suspension, `null` for a permanent ban) that the `AuthRepository` SHALL parse and branch on, emitting one of two banned sub-states. The discriminator is **null-ness** (non-null ⇒ suspension, including a non-null value already in the past; `null` ⇒ permanent); if the field is absent or unparseable (e.g. an older backend), the client SHALL default to the **permanent** sub-state (the safe degrade — permanent-ban copy plus the appeal entry; eligibility is re-derived server-side on submit, so a caller who is no longer banned gets the appeal form's inline not-eligible error, never a misrouted action). The limited `appeal_token` is captured into the in-memory appeal-session holder **before** the sub-state branch, so capture is independent of which sub-state is emitted. Both sub-states remain on `SignInScreen` with the "Masuk dengan Google" CTA **enabled** (label `cta_signin_google`): a tap re-runs the full sign-in flow, which re-checks the account against the backend (per the dedicated re-check scenarios below). A fresh `403` re-captures the new `appeal_token` and re-derives the sub-state and its copy from the new `suspended_until`; a `200` (the ban was lifted by an admin, by an approved appeal, or by the suspension-expiry worker) takes the standard success path to `HomeRoute`; any other result of a re-check maps exactly as listed in this requirement, except a cancelled re-check (the user dismissed the Google account picker), which keeps the banned sub-state shown before the tap because nothing was re-checked. While a re-check is in flight, the CTA shows `signin_loading` disabled and the banner and the appeal entry are hidden. Repeated re-check taps are bounded server-side by the `/signin` per-IP limiter (`rate-limit-infrastructure` § "Application-level rate limits on the unauthenticated auth endpoints"; a `429` maps to `SignInOutcome.RateLimited`). This replaces the earlier retry-prevention rule (the CTA disabled and tap-rejected while banned, from `appeal-sign-in-ban-distinction` #418, carried by `mobile-permanent-ban-appeal` #503 and #587), by operator decision 2026-12-11 (#648): a disabled CTA left a banned user with no in-app way to see a lifted or escalated ban until the app was force-stopped. The sub-states are:
  - **`suspended_until` non-null (7-day suspension)** → emit the *suspension* banned sub-state whose user-facing copy is `stringResource(Res.string.signin_error_suspended)` (a net-new suspension-specific message, e.g. "Akun kamu sedang ditangguhkan sementara. Kamu bisa mengajukan banding."). The suspension sub-state surfaces the "Ajukan banding" appeal entry (per `mobile-appeal`).
  - **`suspended_until` null (permanent ban)** → emit the *permanent* banned sub-state whose user-facing copy is `stringResource(Res.string.signin_error_banned)` ("Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru."). The permanent sub-state ALSO surfaces the "Ajukan banding" appeal entry (per `mobile-appeal`); the copy stays distinct from the suspension copy so the user knows the action has no end date.

  This resolves issue #187 (`mobile-auth-signin-suspended-user-copy-split`) and the appeal-routing half of #391. The backend differentiation is the `suspended_until` field on the existing `account_banned` 403 — NOT a separate `account_suspended` code (an earlier revision of this requirement hinted at `account_suspended`; that mechanism is superseded — see this change's `design.md` for the rationale). The mobile copy split is keyed on that field; the appeal entry is shown for BOTH sub-states (the permanent-ban support-only routing was retired by `mobile-permanent-ban-appeal`, issue #503). The previous "uniform permanent-ban copy for suspended users" Mobile #3 behavior is removed.
- **HTTP 401 with `error = "invalid_id_token"`**: emit an error state whose user-facing copy is `stringResource(Res.string.signin_error_token_invalid)` ("Sesi Google bermasalah. Coba lagi."); automatically re-invoke `GoogleSignInClient.signIn()` ONCE; if the re-invocation also produces a 401, remain on the error state and require a manual retry tap. The retry counter SHALL be **screen-state-local** (held in the `SignInScreen`'s composition state) — re-entering `SignInScreen` (e.g., after a process death + relaunch) SHALL reset the counter to zero.
- **HTTP 5xx, a `403` whose `error` is NOT `"account_banned"` or a `404` whose `error` is NOT `"user_not_found"` (an edge/WAF response in front of the origin), OR network/IO failure**: emit an error state whose user-facing copy is `stringResource(Res.string.signin_error_network)` ("Tidak bisa terhubung. Periksa koneksi internet kamu."); CTA changes label to "Coba lagi" and re-invokes the full flow on tap.
- **`GoogleSignInResult.UserCancelled`**: emit no error state (cancellation is not a failure); `SignInScreen` returns to the initial CTA-visible state, or, for a re-check started from a banned sub-state, to that banned sub-state (see the 403 bullet).
- **`GoogleSignInResult.Failed(message)`**: emit the same `NetworkError` UI state as the HTTP 5xx / network-IO path (user-facing copy `signin_error_network`); the Google ceremony failing pre-backend is operationally indistinguishable from a network failure from the user's perspective; the `message` payload SHOULD be emitted to Sentry / OTel logs (NOT to the user-facing UI) for diagnosis.

There SHALL NOT be a generic "Sign-in failed" fallthrough — every observed result from the flow maps to exactly one explicit outcome (a navigation event OR an error state) among those listed above. Error states SHALL NOT render the Google account `email` or `displayName` from `GoogleSignInResult.Success` in any user-facing UI (no "Hi, foo@example.com — try again?" pattern); the `displayName` MAY be surfaced ONLY post-authentication, on screens behind the auth gate.

#### Scenario: 200 success persists tokens and navigates to Home

- **GIVEN** a successful Google ID-token exchange producing backend response `200 { access_token: "at-X", refresh_token: "rt-Y", expires_in: 900 }`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** `SecureTokenStore.write(TokenPair("at-X", "rt-Y", <epoch-millis-now + 900_000>))` is called exactly once AND a navigation event routing to `HomeRoute` (via `backStack.replaceAll(HomeRoute)`) is emitted

#### Scenario: 404 sets the pending identity and navigates to AgeGateRoute

- **GIVEN** backend response `404 { error: { code: "user_not_found" } }` for a `GoogleSignInResult.Success(idToken="g-id", ...)`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the `PendingSignupIdentity` holder is set to `idToken = "g-id"` AND a navigation event appending `AgeGateRoute` to the back stack is emitted (the identity is read from the holder, NOT carried as a route parameter) AND NO on-`SignInScreen` error banner is emitted (the `signin_error_no_account` copy is NOT shown) AND no token write is performed

#### Scenario: 403 suspension emits suspension copy and surfaces the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, suspended_until: "2026-07-03T00:00:00Z", appeal_token: "<jwt>" }` (a non-null future `suspended_until`)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_suspended` AND the UI state's `ctaEnabled` field is `true` (a tap re-checks the account) AND the suspension banned sub-state surfaces the "Ajukan banding" appeal entry AND the `appeal_token` is captured into the appeal-session holder

#### Scenario: 403 permanent ban emits permanent-ban copy and surfaces the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, suspended_until: null, appeal_token: "<jwt>" }` (a null `suspended_until`)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_banned` AND the UI state's `ctaEnabled` field is `true` (a tap re-checks the account) AND the permanent banned sub-state surfaces the "Ajukan banding" appeal entry AND the `appeal_token` is captured into the appeal-session holder

#### Scenario: 403 with an absent suspended_until safe-degrades to the permanent sub-state with the appeal entry

- **GIVEN** backend response `403 { error: { code: "account_banned" }, appeal_token: "<jwt>" }` with NO `suspended_until` key (or an unparseable value)
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the permanent banned sub-state is emitted (copy `Res.string.signin_error_banned`, `ctaEnabled = true`) AND the "Ajukan banding" appeal entry is surfaced AND the flow never throws

#### Scenario: 401 invalid_id_token auto-retries once

- **GIVEN** backend responds `401 { error: { code: "invalid_id_token" } }` on the first call AND responds `200 { ... }` on a subsequent call
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the first 401
- **THEN** `GoogleSignInClient.signIn()` is invoked a second time within the same flow AND the second call's resulting ID token is submitted via a second `POST /api/v1/auth/signin` AND on the second success the standard token-persist + navigation path runs (per the 200 scenario)

#### Scenario: Network failure emits network error with retry CTA

- **GIVEN** the Ktor MockEngine throws `IOException("connection refused")` on the request
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the exception
- **THEN** the emitted UI state's error message text equals the runtime value of `Res.string.signin_error_network` AND the UI state's CTA label equals the runtime value of `Res.string.cta_retry` (NOT `Res.string.cta_signin_google` in this state)

#### Scenario: User cancellation produces no error state

- **GIVEN** the screen is in its initial state (no banned sub-state held) AND `GoogleSignInClient.signIn()` returns `GoogleSignInResult.UserCancelled`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the cancellation
- **THEN** no error message is emitted; the UI state remains in the initial CTA-visible state (no banner, no disabled CTA, no navigation)

#### Scenario: 401 invalid_id_token second attempt also failing emits terminal InvalidIdToken state

- **GIVEN** backend responds `401 { error: { code: "invalid_id_token" } }` on the first call AND `401 { error: { code: "invalid_id_token" } }` on the auto-retry second call
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the second 401
- **THEN** the emitted UI state's error message equals `Res.string.signin_error_token_invalid` AND `GoogleSignInClient.signIn()` is NOT invoked a third time (the retry budget is exhausted at one) AND the CTA returns to its initial label ("Masuk dengan Google") with `ctaEnabled = true` so the user can manually tap to start a fresh flow

#### Scenario: 401 invalid_id_token retry counter is screen-state-local and resets across SignInScreen re-entries

- **GIVEN** the user just exhausted the auto-retry budget (two consecutive 401s within one flow) AND has navigated AWAY from `SignInScreen` (e.g., closed the app, was routed to `HomeRoute` by an unrelated path then back to `SignInRoute` via 401-clear, OR the process died and relaunched)
- **WHEN** `SignInScreen` is re-composed AND the user taps the CTA again
- **THEN** the auto-retry counter starts fresh at zero — the next 401 (if any) triggers ONE auto-retry per the canonical mapping, NOT zero (the counter is NOT persisted to disk, NOT persisted across back-stack pops)

#### Scenario: GoogleSignInResult.Failed maps to NetworkError state

- **GIVEN** `GoogleSignInClient.signIn()` returns `GoogleSignInResult.Failed("Credential Manager failed to reach Google's servers")`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the result
- **THEN** the emitted `SignInOutcome` is `NetworkError` (NOT a silent no-op, NOT a separate `UnexpectedFailure` state — the user-perceived experience is "the Google sign-in didn't work because of a connectivity issue") AND the UI banner copy equals `Res.string.signin_error_network` AND the `message` payload IS emitted to Sentry / OTel logs (for diagnosis) but is NOT rendered to user-facing UI

#### Scenario: Tapping the CTA in a banned sub-state re-checks the account

- **GIVEN** UI state is in a banned sign-in sub-state (suspension OR permanent) with `ctaEnabled = true`, the banned banner and the "Ajukan banding" entry shown
- **WHEN** the user taps the "Masuk dengan Google" CTA, including after a plain back from the appeal screen while the appeal token is still held
- **THEN** `AuthRepository.signInWithGoogle()` is entered again (a fresh Google ceremony and `POST /api/v1/auth/signin`) AND while it is in flight the CTA shows the `signin_loading` label disabled AND neither the banned banner nor the "Ajukan banding" entry is shown AND an appeal-entry click that still lands (same frame, accessibility) does not open the appeal

#### Scenario: A re-check while still banned refreshes the banned copy

- **GIVEN** UI state is in the suspension sub-state (from a `403` with `suspended_until: "2026-07-03T00:00:00Z"`) AND the account has since been escalated to a permanent ban, so `POST /api/v1/auth/signin` now returns `403 { error: { code: "account_banned" }, appeal_token: "<new-jwt>" }` with no `suspended_until`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the UI state shows the permanent sub-state (copy `Res.string.signin_error_banned`, NOT the stale `signin_error_suspended`) AND the "Ajukan banding" entry AND `ctaEnabled = true` AND no navigation event is emitted AND the appeal-session holder now holds `<new-jwt>`; a fresh `403` carrying a new non-null `suspended_until` likewise re-derives the suspension sub-state from it

#### Scenario: A re-check after the suspension expired signs the user in

- **GIVEN** UI state is in the suspension sub-state AND the suspension-expiry worker has since lifted it (`is_banned = FALSE`), so `POST /api/v1/auth/signin` now returns `200 { access_token, refresh_token, expires_in }`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the standard 200 path runs (tokens persisted, the held appeal token dropped) AND a navigation event routing to `HomeRoute` is emitted

#### Scenario: A re-check after an admin unban signs the user in

- **GIVEN** UI state is in the permanent sub-state AND an admin has since unbanned the account, so `POST /api/v1/auth/signin` now returns `200 { access_token, refresh_token, expires_in }`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the standard 200 path runs (tokens persisted, the held appeal token dropped) AND a navigation event routing to `HomeRoute` is emitted

#### Scenario: A cancelled re-check keeps the banned state

- **GIVEN** UI state is in a banned sub-state (suspension OR permanent)
- **WHEN** the user taps the CTA and then dismisses the Google account picker (`GoogleSignInResult.UserCancelled`)
- **THEN** the UI state returns to the same banned sub-state (the same banned banner, the "Ajukan banding" entry, `ctaEnabled = true`) AND no navigation event is emitted

#### Scenario: A rate-limited re-check shows the rate-limited state

- **GIVEN** UI state is in a banned sub-state AND the caller's IP has exhausted the `/signin` cap, so `POST /api/v1/auth/signin` returns `429` with `Retry-After`
- **WHEN** the user taps the CTA and the re-check resolves
- **THEN** the UI state is the `RATE_LIMITED` banner with the `cta_retry` label (per `rate-limit-infrastructure` § "Mobile maps a signin 429 to a rate-limited outcome") AND no navigation event is emitted

#### Scenario: A 403 without account_banned is the network state, not a ban

- **GIVEN** a `403` from in front of the origin whose body carries no `error.code = "account_banned"` (for example an HTML edge-block page) for a `GoogleSignInResult.Success`
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the outcome is `NetworkError` (copy `signin_error_network`), NOT a banned sub-state, AND no appeal token is stashed

#### Scenario: A 404 without user_not_found is the network state, not a signup

- **GIVEN** a `404` from in front of the origin whose body carries no `error.code = "user_not_found"` for a `GoogleSignInResult.Success`, while an appeal token is held
- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow processes the response
- **THEN** the outcome is `NetworkError` (copy `signin_error_network`), NOT `NoAccount`, AND no navigation to `AgeGateRoute` is emitted AND the held appeal token is kept

#### Scenario: No error-state UI renders Google email or displayName

- **GIVEN** the in-flight `GoogleSignInResult.Success(idToken="g-id", displayName="Test User", email="test@example.com")` followed by ANY non-200 backend response that produces a `SignInScreen` error state (403 suspension, 403 permanent, 401, 5xx — note `404` no longer produces a `SignInScreen` error state; it sets `PendingSignupIdentity` and navigates to `AgeGateRoute`, whose PII discipline is covered by the `mobile-age-gate` capability)
- **WHEN** the resulting error-state UI is rendered
- **THEN** the rendered tree contains NO node whose text contains the substring `"test@example.com"` AND NO node whose text contains the substring `"Test User"` (the PII payload from `GoogleSignInResult.Success` is consumed only for the backend API call body; it is NOT plumbed into any error-state banner / disclaimer / debug text)

#### Scenario: Double-tap on CTA rejects the second concurrent invocation

- **GIVEN** `AuthRepository.signInWithGoogle()` is currently in-flight (first invocation suspended on the Google ceremony or the backend call)
- **WHEN** the user taps the CTA a second time within the same in-flight window
- **THEN** the second invocation either (a) is silently rejected via an `isInFlight` guard in `AuthRepository` (the first call completes normally; the second call returns immediately without re-invoking `GoogleSignInClient.signIn()`), OR (b) the CTA is visibly transitioned to a disabled / `signin_loading` state for the duration of the in-flight window (preventing a second tap). The implementation MAY choose either pattern; both prevent the race-condition outcome where TWO concurrent token writes hit `SecureTokenStore`

### Requirement: RootRouterScreen routes based on token presence

The navigation back stack SHALL be seeded with `RootRoute` as its start destination; `RootRoute` maps (via the `entryProvider`) to the `RootRouterScreen` composable (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/RootRouterScreen.kt`). On first composition, `RootRouterScreen` SHALL read `SecureTokenStore.read()` once (in a `LaunchedEffect`-suspended scope, via `AuthRepository.isAuthenticated()`) and route via `backStack.replaceAll(...)` (the clear-and-set back-stack operation):

- If `read()` returns a non-null `TokenPair`, replace-all with `HomeRoute` — unless the device holds no consent snapshot (`ConsentSnapshotStore.read() == null`), in which case the consent re-gate interposes `ConsentRoute` instead (owned by `mobile-analytics-consent` § "RootRouter re-gates token-bearing users who never completed consent"), or, with a consent snapshot present, an onboarding is pending on the device, in which case `OnboardingRoute` is opened instead (`mobile-onboarding` § "Onboarding runs once after a sign-up, on the device that signed up"). **The token gate itself remains PRESENCE-only** — it does NOT compare `accessExpiresAtEpochMillis` against the current time. Whether the persisted access token is still fresh or already expired is decided lazily, downstream, by the Ktor `Auth` plugin: `loadTokens` attaches the persisted access token, and on the first authenticated `401` `refreshTokens` exchanges the refresh token for a new pair (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). The stored `accessExpiresAtEpochMillis` is retained on the `TokenPair` for a future pre-emptive-refresh optimization in `loadTokens`, but is intentionally NOT a routing gate (the project cannot cheaply know the refresh-token's own expiry client-side, so "a `TokenPair` exists" is the routing signal and the backend is the authority on refresh-token validity).
- If `read()` returns `null`, replace-all with `GuestHomeRoute`, or with `SignInRoute` when a sign-up was refused on this device (`mobile-guest-browse` § "A refused sign-up closes guest browsing on the device"). This is the cold-start rule only: sign-out, a terminal session expiry and the age-gate exit still replace-all with `SignInRoute`.

While the `read()` is in-flight, the screen SHALL render a splash composition (brand logo centered + `CircularProgressIndicator`); no token-bearing decisions are made before the read completes.

#### Scenario: Token present routes to HomeScreen

- **GIVEN** `SecureTokenStore` contains `TokenPair("at-X", "rt-Y", <future-epoch-millis>)` AND `ConsentSnapshotStore.read()` returns a persisted snapshot (consent was completed on this device) AND no onboarding is pending
- **WHEN** the app launches with `RootRoute` as the seeded start destination
- **THEN** the in-flight read completes, AND `backStack.replaceAll(HomeRoute)` is invoked; the visible entry post-route is `HomeRoute` (the `HomeScreen` composable)

#### Scenario: Token absent routes to the guest home

- **GIVEN** `SecureTokenStore.read()` returns `null` AND no refused sign-up on this device
- **WHEN** the app launches with `RootRoute` as the seeded start destination
- **THEN** `backStack.replaceAll(GuestHomeRoute)` is invoked; the visible entry post-route is `GuestHomeRoute` (the `GuestHomeScreen` composable)

#### Scenario: Splash composition renders while token check is in-flight

- **GIVEN** a `SecureTokenStore` test stub that suspends indefinitely on `read()`
- **WHEN** `RootRouterScreen` is composed
- **THEN** the rendered tree contains the brand logo node AND a `CircularProgressIndicator`; the screen does NOT make a routing decision (the back stack is unchanged — still `[RootRoute]`)

#### Scenario: Persisted TokenPair with a still-fresh access token routes to HomeScreen

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now + 1)` (one millisecond in the future) AND a consent snapshot is present AND no onboarding is pending
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is `HomeRoute` — the router gates on token PRESENCE (non-null `TokenPair`), NOT on the expiry comparison; a fresh access token simply means the Ktor `Auth` plugin won't need to refresh on the first authenticated call

#### Scenario: Persisted TokenPair with an already-expired access token still routes to HomeScreen

- **GIVEN** `SecureTokenStore.read()` returns `TokenPair("at-X", "rt-Y", accessExpiresAtEpochMillis = now)` (epoch equals current time, i.e. the access token is at/past expiry) AND a consent snapshot is present AND no onboarding is pending
- **WHEN** `RootRouterScreen` is composed
- **THEN** the routing decision is still `HomeRoute` — the presence-only gate does NOT distinguish fresh from expired access tokens; `RootRouterScreen` does NOT compare the expiry or pre-emptively refresh. The Ktor `Auth` plugin refreshes lazily on the first authenticated request (or, on refresh failure, `SessionInvalidator` clears the store + re-routes to `SignInRoute`). This is why both the `now + 1` and `now` cases route identically: routing is presence-driven, expiry handling is the Auth plugin's concern.

#### Scenario: Post-Banned process restart routes to the guest home with token cleared

- **GIVEN** a previous flow ended in `SignInOutcome.Banned` AND no token was persisted (per the `Banned` scenario, `SecureTokenStore.write` is NOT called) AND the user kills the app
- **WHEN** the app relaunches with `RootRoute` as the seeded start destination
- **THEN** `SecureTokenStore.read()` returns `null` AND the routing decision is `GuestHomeRoute`; the previous `Banned` UI state is NOT restored across process death (which is correct — the Banned state is composition-local; the user MUST re-attempt sign-in from the guest home to get the up-to-date banned status from the backend)

### Requirement: device_fingerprint_hash omitted in Mobile #3

The `POST /api/v1/auth/signin` and `POST /api/v1/auth/refresh` requests issued by the mobile app in this change SHALL NOT include the `device_fingerprint_hash` JSON field in the request body. The omission MUST be intentional per Decision 9 (attestation deferred per `docs/06-Security-Privacy.md` § Attestation) and is compatible with the auth-signin spec's "MUST NOT be required for sign-in to succeed" guarantee.

Adding the field when attestation lands is deferred per `docs/08-Roadmap-Risk.md` § Phase 3 (attestation) / `docs/06-Security-Privacy.md` § Attestation.

#### Scenario: signin request body does not carry device_fingerprint_hash

- **WHEN** the `AuthRepository.signInWithGoogle(...)` flow makes the `/signin` API call
- **THEN** the captured outbound JSON body contains no `device_fingerprint_hash` key (verifiable via `body.toString().contains("device_fingerprint_hash") == false` OR via a parsed-JSON assertion)

#### Scenario: canonical docs track the attestation fingerprint deferral

- **WHEN** inspecting `docs/08-Roadmap-Risk.md` § Phase 3 (attestation) and `docs/06-Security-Privacy.md` § Attestation after this change is applied
- **THEN** the deferral of `device_fingerprint_hash` (identifier `mobile-auth-signin-attestation-fingerprint-hash`, referencing this Mobile #3 omission as the trigger) is tracked there as the landing context for adding the field when attestation lands

### Requirement: AuthRepository orchestrates the sign-in flow

The mobile app SHALL ship an `AuthRepository` class (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/auth/AuthRepository.kt`) registered as a Koin singleton in `mobileModule`, exposing at minimum:

- `suspend fun signInWithGoogle(): SignInOutcome` — orchestrates the full ceremony (GoogleSignInClient → backend `/signin` → token persistence → outcome emission).
- `suspend fun isAuthenticated(): Boolean` — returns whether a persisted `TokenPair` exists (`SecureTokenStore.read() != null`). Presence-only — it does NOT evaluate `accessExpiresAtEpochMillis` (staleness is handled lazily by the Ktor `Auth` plugin per the RootRouterScreen requirement).
- `suspend fun handleTerminal401()` — called by the Ktor `Auth` plugin's `refreshTokens` callback returning `null`; clears the store and triggers re-route to SignInScreen.

`SignInOutcome` is a sealed type modeling six distinct UI states from Decision 7 — `Success`, `NoAccount`, `Banned`, `InvalidIdToken`, `NetworkError`, `Cancelled`. The state count is six (not seven) because `GoogleSignInResult.Failed(message)` from the ceremony layer + HTTP 5xx / network IO failures from the API layer BOTH map to the same `NetworkError` outcome (per Decision 7's table where those two result rows share the user-facing copy `signin_error_network`); the Decision 7 table has seven RESULT rows that converge into six distinct OUTCOMES.

#### Scenario: AuthRepository is registered as a Koin singleton

- **WHEN** inspecting the commonMain Koin module file (`MobileModule.kt`)
- **THEN** the module declares `single<AuthRepository> { ... }` (or equivalent factory binding) constructing `AuthRepository` with `GoogleSignInClient`, `SecureTokenStore`, and `HttpClient` (or `AuthApiClient`) dependencies

#### Scenario: signInWithGoogle composes GoogleSignInClient + backend call + token write

- **GIVEN** stubbed `GoogleSignInClient` returning `Success("google-id", "Test User", "test@example.com")` AND stubbed Ktor MockEngine returning 200 with `{access_token, refresh_token, expires_in}` AND a clean `SecureTokenStore`
- **WHEN** `AuthRepository.signInWithGoogle()` is invoked
- **THEN** the returned outcome is `SignInOutcome.Success` AND `SecureTokenStore.read()` returns a non-null `TokenPair` matching the response AND the captured backend request body parses as `{provider: "google", id_token: "google-id"}`

### Requirement: Terminal-401 re-route to SignInScreen is delivered reliably

The mobile app SHALL deliver the terminal-401 session-invalidation signal (refresh failed → store cleared) to the re-route observer such that the signal is NEVER lost due to subscriber timing — including when `SessionInvalidator.invalidate()` is invoked **before** the re-route observer (`SessionExpiryEffect`) begins collecting (e.g. during cold start, or while no screen hosting the observer is composed). The delivery mechanism SHALL buffer a pre-subscription signal and deliver it to the first collector, and SHALL be consume-once: after a signal is delivered and the user subsequently re-authenticates, a freshly-mounted observer MUST NOT replay a stale invalidation (no spurious re-route loop). This is a NEW delivery-reliability guarantee: the existing "Ktor HTTP client attaches Bearer token and handles 401 refresh" requirement (and its "Refresh failure produces terminal 401 + store cleared by AuthRepository" scenario) establishes THAT a re-route fires on terminal 401 but does not constrain delivery reliability against subscriber timing; that existing behavior is unchanged and is not contradicted here.

#### Scenario: invalidate() before the observer subscribes still re-routes
- **GIVEN** `SessionInvalidator.invalidate()` is invoked before any `SessionExpiryEffect` collector is subscribed
- **WHEN** the collector subsequently subscribes
- **THEN** it observes the buffered invalidation AND performs `replaceAll(SignInRoute)` (the signal is not dropped)

#### Scenario: consume-once — no stale replay after re-login
- **GIVEN** one invalidation has been delivered and consumed AND the user has signed back in
- **WHEN** a fresh `SessionExpiryEffect` collector subscribes
- **THEN** it does NOT immediately re-route to `SignInScreen` (the prior invalidation is not replayed)

#### Scenario: signal carrier is not a replay=0 SharedFlow
- **WHEN** inspecting `SessionInvalidator`'s signal carrier
- **THEN** it is a buffered consume-once carrier (a `Channel`/`receiveAsFlow` or equivalent) — NOT a `MutableSharedFlow(replay = 0)` whose emission is lost when there is no active subscriber

### Requirement: Involuntary logout shows a session-expired notice on SignInScreen

When the app routes to `SignInScreen` because of an **involuntary** session invalidation (terminal 401), the screen SHALL display a session-expired notice sourced from CMP Resources (a new key, e.g. `signin_session_expired` = "Sesi kamu berakhir. Masuk lagi untuk lanjut."). The notice MUST be distinct from the connectivity-error string (`signin_error_network`) and MUST NOT appear when the user opens the screen from the guest home. It MUST NOT appear together with a banned sub-state ("A ban during use shows its reason on SignInScreen"). All copy via `stringResource` — no hardcoded UI text (per the mobile-strings invariant). The involuntary-entry signal SHALL be carried to the screen without persistence (a NavKey argument or the in-memory re-auth holder), not inferred from token state alone.

#### Scenario: involuntary re-route renders the session-expired notice
- **GIVEN** `SignInScreen` is entered via a terminal-401 re-route
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.signin_session_expired)` AND does NOT contain `stringResource(Res.string.signin_error_network)`

#### Scenario: opening sign-in from the guest home shows no session-expired notice
- **GIVEN** `SignInScreen` is opened from the guest home (not via an involuntary re-route), including when an earlier involuntary re-route in the same process ended without a sign-in
- **THEN** the session-expired notice is NOT rendered

#### Scenario: no hardcoded session-expired string in source
- **WHEN** scanning `SignInScreen` source (comments stripped)
- **THEN** the session-expired copy appears only via `stringResource(Res.string.signin_session_expired)`, with no inline string literal

### Requirement: A ban during use shows its reason on SignInScreen

An account can be suspended or banned while the app holds a valid access token. Every authenticated request is then answered with `403 account_banned` (`auth-jwt`), which carries no reason to show and which repositories map to a network error or to their route's own `403` outcome (blocked, Premium needed). The shared `HttpClient` SHALL react to that answer, on any request that carried a bearer token, by running one refresh through `TokenRefresher`'s single-flight, only while the store still holds the access token that the request carried. The rule SHALL live once, next to the terminal-401 rule in the shared client. The caller still receives its `403`.

When a refresh, started by this rule or by any other trigger, is refused with `account_banned` and the body carries an `appeal_token` (`auth-session`), the app SHALL store the token and the parsed `suspended_until` in the in-memory appeal-session holder before it invalidates the session. `SignInScreen` SHALL then open in the banned sub-state: the suspension or permanent-ban copy, the "Ajukan banding" entry and an enabled CTA. The session-expired notice SHALL NOT be shown together with a banned sub-state, because the ban is the reason. A refusal without an `appeal_token` (an older server) SHALL keep the plain session-expired notice, because a suspension could not be told from a permanent ban.

If the refresh fails without a refusal, the session SHALL be kept, the request SHALL NOT be rerun, and the next request tries again. If the refresh succeeds (the ban was lifted meanwhile), the session SHALL go on and the next request SHALL carry the new access token. The logout call (`mobile-settings`) SHALL NOT start this refresh, so a banned account signs out like any other, and a confirmed logout SHALL leave no appeal token in the holder. Any other `403` SHALL reach the caller unchanged, with a readable body and without a refresh.

#### Scenario: A suspension during use ends the session once and shows the reason

- **GIVEN** a stored `TokenPair` whose access token has not expired, three requests in flight that the server answers with `403 account_banned`, AND a refresh that it refuses with `403 account_banned`, an `appeal_token` and a `suspended_until`
- **WHEN** the answers arrive
- **THEN** exactly ONE `POST /api/v1/auth/refresh` is observed AND the store is cleared once AND the appeal-session holder has the token and the expiry AND `SignInScreen` shows `signin_error_suspended` with the "Ajukan banding" entry and without `signin_session_expired`

#### Scenario: A ban found when the app returns shows the same screen

- **GIVEN** a stored `TokenPair` whose access token has expired AND an account that was permanently banned meanwhile
- **WHEN** the proactive refresh on resume, or the refresh after a `401`, is refused with `403 account_banned` and an `appeal_token` without `suspended_until`
- **THEN** `SignInScreen` shows `signin_error_banned` with the "Ajukan banding" entry

#### Scenario: Another 403 does not touch the session

- **WHEN** a request is answered with a `403` whose `error.code` is not `account_banned`
- **THEN** no refresh runs AND the session is kept AND the caller can read the body

#### Scenario: The refresh fails

- **GIVEN** a request answered with `403 account_banned` AND a refresh that fails in transit twice
- **WHEN** the request returns
- **THEN** the caller receives the `403` AND the request was sent once AND the session is kept

#### Scenario: The ban was lifted before the refresh

- **GIVEN** a request answered with `403 account_banned` AND a refresh that succeeds
- **WHEN** the next authenticated request is sent
- **THEN** it carries the new access token AND the session was not ended

#### Scenario: A banned account signs out like any other

- **GIVEN** a signed-in account that was banned while the app is open
- **WHEN** the user confirms "Keluar" and the logout call is answered with `403 account_banned`
- **THEN** no refresh runs AND the session is not invalidated before the wipe AND the token store is cleared AND the appeal-session holder is empty

#### Scenario: A logout with an expired access token keeps no appeal token

- **GIVEN** the same account with an expired access token
- **WHEN** the user confirms "Keluar", the logout call is answered with `401`, and the refresh is refused with `403 account_banned` and an `appeal_token`
- **THEN** the token store is cleared AND the appeal-session holder is empty

### Requirement: Proactive preemptive token refresh on app resume within the expiry window

The mobile app SHALL, on each app-root `Lifecycle.Event.ON_RESUME` (which covers both the cold-start first resume and every foreground return), read the stored `TokenPair.accessExpiresAtEpochMillis` and, when the access token is within **5 minutes** of expiry (or already expired) AND a token pair exists, trigger a single proactive refresh **asynchronously and non-blocking** — it MUST NOT block composition or the first frame. The proactive refresh SHALL share the **single-flight** refresh path with the reactive (Ktor `Auth` bearer) refresh, so that concurrent proactive + reactive attempts perform **exactly ONE** refresh: one network `POST /api/v1/auth/refresh`, plus at most one immediate retry of it when it fails without a refusal from our server or a `429` (#673, #677) (preserving the existing "Concurrent 401s … retry once" guarantee). Reactive 401-triggered refresh remains the fallback and is otherwise unchanged. A proactive refresh SHALL follow the same rule as the reactive one for which answers end the session ("Ktor HTTP client attaches Bearer token and handles 401 refresh"): our server's refusal SHALL invoke the same `SessionInvalidator` path (→ the reliable re-route above), and any other failure SHALL keep the session, show nothing, and leave the next request or resume to refresh again. This realizes the preemptive-refresh behavior prescribed by `docs/05-Implementation.md` § Session management (line 38), which the client previously stored the expiry for but never acted on. The lifecycle hook SHALL be implemented in commonMain via the already-present `lifecycle-runtime-compose` (no new dependency, no vendor SDK import outside `:infra:*`).

#### Scenario: resume within the expiry window refreshes once, non-blocking
- **GIVEN** a stored `TokenPair` whose access token expires in less than 5 minutes
- **WHEN** the app-root `ON_RESUME` fires
- **THEN** exactly one `POST /api/v1/auth/refresh` is issued off the UI/composition path AND subsequent requests carry the refreshed access token (no user-visible 401→refresh round-trip)

#### Scenario: resume outside the expiry window does not refresh
- **GIVEN** a stored `TokenPair` whose access token expires in more than 5 minutes
- **WHEN** the app-root `ON_RESUME` fires
- **THEN** no proactive `POST /api/v1/auth/refresh` is issued

#### Scenario: single-flight across proactive and reactive refresh
- **GIVEN** a proactive refresh is in flight
- **WHEN** a concurrent authenticated request receives a 401 and triggers the reactive refresh
- **THEN** exactly ONE network `POST /api/v1/auth/refresh` occurs (the second path awaits the in-flight refresh and reuses its result), or two when the first fails without a refusal from our server or a `429` and is retried once inside the same single-flight

#### Scenario: proactive refresh with a rejected refresh token re-routes
- **GIVEN** the app-root `ON_RESUME` triggers a proactive refresh
- **WHEN** the refresh endpoint returns 401 with the server's error body, code `refresh_token_invalid`
- **THEN** `SessionInvalidator.invalidate()` runs AND the app reliably re-routes to `SignInScreen` (with the session-expired notice)

#### Scenario: proactive refresh answered by a proxy keeps the session
- **GIVEN** the app-root `ON_RESUME` triggers a proactive refresh
- **WHEN** the refresh endpoint answers `403` with an HTML body
- **THEN** `SessionInvalidator.invalidate()` is not called AND the stored `TokenPair` is unchanged AND the next `ON_RESUME` inside the expiry window refreshes again

### Requirement: Post-re-auth destination preservation

After an involuntary session invalidation, the app SHALL capture the user's current destination **before** re-routing to `SignInScreen`, and on a successful re-authentication SHALL return the user to that captured destination rather than `HomeRoute` — except when the captured destination is itself an auth/sign-in route, in which case it SHALL fall back to `HomeRoute`. The captured destination SHALL be held **in memory only** (a Koin `single` holder mirroring the existing `PendingSignupIdentity` pattern — never persisted, never placed on a NavKey) and SHALL be cleared once consumed. Creating an account SHALL clear it too: it belongs to the session that expired, not to the new account. A restored destination that needs fresh data re-fetches on mount.

#### Scenario: destination restored after involuntary re-auth
- **GIVEN** the user was on a non-auth destination when an involuntary terminal-401 occurred AND the destination was captured before the re-route
- **WHEN** the user re-authenticates successfully
- **THEN** the app navigates to the captured destination (not `HomeRoute`) AND the captured destination is cleared

#### Scenario: captured auth route falls back to Home
- **GIVEN** the captured destination is an auth/sign-in route
- **WHEN** re-authentication succeeds
- **THEN** the app navigates to `HomeRoute` (it does not restore into the auth flow)

#### Scenario: captured destination is in-memory only
- **WHEN** inspecting the destination-capture holder
- **THEN** it is an in-memory Koin `single` (mirroring `PendingSignupIdentity`) that is not persisted to disk and is not carried on a NavKey

#### Scenario: a new account does not inherit the destination
- **GIVEN** a session expired and its destination was captured
- **WHEN** the user creates an account from the sign-in screen instead of signing in again
- **THEN** the captured destination and the session-expired mark are cleared

### Requirement: SignInScreen state is owned by an entry-scoped SignInViewModel

`SignInScreen` SHALL hold NO screen state in composition-scoped `remember { mutableStateOf(...) }` and SHALL launch NO network work on `rememberCoroutineScope()`. Instead the mobile app SHALL ship a `SignInViewModel` (androidx `ViewModel` in commonMain, file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/SignInViewModel.kt`), resolved via `viewModel { … }` scoped to the `SignInRoute` Nav3 entry (the established `:mobile:app` state-holder convention, docs/11 §2.2), that owns the sign-in outcome and the in-flight flag. The ViewModel SHALL expose exactly ONE `uiState: StateFlow<SignInUiState>` produced from a private `MutableStateFlow<VmState>` via `stateIn(viewModelScope, WhileSubscribed(5_000), initial)`, where the projection delegates to the existing pure `signInUiState(outcome, inFlight)` function (which is unchanged). Because the state holder is an entry-scoped ViewModel, an Android configuration change (rotation, theme flip, font-scale, fold) SHALL NOT reset the sign-in outcome / in-flight state, and the Google Sign-In ceremony — launched on `viewModelScope` — SHALL NOT be cancelled by recomposition or configuration change. All other observable behavior (CTA label/enabled mapping, error banners, banned-state appeal entry, the involuntary-logout session-expired notice, PII discipline) SHALL be preserved exactly.

#### Scenario: SignInViewModel exposes one uiState StateFlow via stateIn

- **WHEN** inspecting `SignInViewModel`
- **THEN** it exposes a single `uiState: StateFlow<SignInUiState>` projected from one private `MutableStateFlow<VmState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)` AND the projection's value equals `signInUiState(outcome, inFlight)` for the held state (the pure function is reused, not reimplemented)

#### Scenario: Sign-in outcome survives a configuration change

- **GIVEN** a `SignInViewModel` whose Google Sign-In ceremony has resolved to `SignInOutcome.NetworkError`, so `uiState.value` shows the RETRY label + NETWORK banner
- **WHEN** the screen composition is recreated (the configuration-change case) and re-collects the **same** entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` still shows the RETRY label + NETWORK banner (the outcome was retained by the ViewModel, not reset to the initial CTA state)

#### Scenario: A double-tap cannot launch two concurrent sign-in ceremonies

- **GIVEN** a `SignInViewModel` backed by a fake `AuthFlow` that counts `signInWithGoogle()` invocations and completes after a suspending delay
- **WHEN** the sign-in action is invoked twice in rapid succession before the first completes
- **THEN** exactly one `signInWithGoogle()` invocation is recorded (the in-flight flag guards re-entry) AND while in flight `uiState.value` shows the LOADING label with the CTA disabled

#### Scenario: No-account path sets the pending identity then raises the age-gate one-shot and clears the consumed outcome

- **GIVEN** a `SignInViewModel` with an injected `PendingSignupIdentity` holder and a fake `AuthFlow` returning `SignInOutcome.NoAccount(idToken = "g-id")`
- **WHEN** the sign-in action runs to completion and the screen consumes the navigation one-shot via `onNavigationHandled()`
- **THEN** `PendingSignupIdentity` was set to `"g-id"` BEFORE the age-gate navigation one-shot was raised AND after consumption the held outcome is cleared (a re-entry to a retained `SignInRoute` does not re-raise the age-gate navigation)

### Requirement: A new session drops the shared client's cached bearer tokens

A new session's requests SHALL never carry a previous session's access token. The Ktor `Auth { bearer }` plugin caches the `BearerTokens` returned by `loadTokens` until its own refresh path runs or the cache is cleared. Logout does not bump `token_version`, so a signed-out account's access token stays valid until it expires (≤ 15 min). Two consequences follow:

- `AuthRepository` SHALL clear every `BearerAuthProvider` cache on the shared `HttpClient` immediately after it persists a NEW session's `TokenPair`, on both sign-in success and sign-up success. It does this via `AuthApiClient.clearCachedBearerTokens()`, a thin wrapper over the shared `HttpClient.clearCachedBearerTokens()` extension (`network/HttpClientFactory.kt`) that `ProactiveTokenRefreshTrigger` also calls after a proactive refresh.
- The first authenticated request of the new session SHALL therefore re-run `loadTokens` and attach the new session's access token, never a previous session's cached one.
- A confirmed logout (`SettingsViewModel.confirmLogout`) SHALL also clear the cache right after it wipes the token store, via `AuthFlow.clearCachedBearerTokens()`. No request sent before the next session, that session's sign-in POST included, then carries the signed-out token.

#### Scenario: After logout and a new sign-in, requests carry the new account's token

- **GIVEN** a production-configured shared `HttpClient` over a MockEngine and a token store holding account A's `TokenPair("at-A", …)`, AND one authenticated request already sent (so the plugin cached `at-A`)
- **WHEN** the store is cleared (logout), account B signs in successfully (the store now holds `TokenPair("at-B", …)`), and another authenticated request is sent
- **THEN** the second request's `Authorization` header is `Bearer at-B`, not `Bearer at-A`

#### Scenario: Sign-up also drops the cached tokens

- **GIVEN** a shared client that cached account A's access token
- **WHEN** a sign-up succeeds and persists account B's `TokenPair`
- **THEN** the next authenticated request carries B's access token

#### Scenario: Logout drops the cached tokens

- **GIVEN** a shared client that cached account A's access token `at-A`
- **WHEN** the logout is confirmed (token store wiped) and another request is sent before any new session
- **THEN** that request carries no `Authorization` header, not `Bearer at-A`

