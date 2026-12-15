## 1. Gate before code

- [x] 1.1 Operator decisions in `design.md` § Operator decisions (2026-12-15, all as recommended)
- [x] 1.2 Re-check the preflight report; rebase on `origin/main`

## 2. Backend: token and realm

- [x] 2.1 `JwtIssuer.issueGuestToken()`: RS256 with `kid`, `scope = "guest"`, random UUID `jti`, 24 h, no `sub` / `token_version`
- [x] 2.2 `AUTH_PROVIDER_GUEST` realm in `AuthPlugin.kt`: `Guest` scheme only, `scope` and `jti` checks, `GuestPrincipal(jti)`, no database read, shared 401 body; register it in `installAuth`
- [x] 2.3 Tests (`GuestRealmTest`): valid guest token reads no `users` row; guest token on a user and an appeal route as `Bearer` and as `Guest` → 401; guest token as `Bearer` on the guest route → 401; user and appeal tokens on the guest route in both schemes → 401; expired, foreign-key, missing-`jti`, non-UUID-`jti`, and UUID-`jti` with a missing or wrong `scope` → 401
- [x] 2.4 Test (`JwtIssuer`): exact claim set, 24 h lifetime, two tokens have different `jti`

## 3. Backend: session issuance

- [x] 3.1 `guest/GuestSessionRateLimiter.kt`: the three tiers in order (modelled on `AuthRateLimiter`), on the bounded dispatcher, releasing the per-IP slots on a global rejection and logging each rejection without the IP
- [x] 3.2 `guest/GuestSessionRoutes.kt`: `POST /api/v1/guest/session`, limiter first, 200 body, 429 with `Retry-After`
- [x] 3.3 Tests: issued without body or header (also the negative guards for #714: no attestation payload needed, a sent fingerprint has no effect); 61st and 62nd in an hour → 429 with positive `Retry-After` and no token; full 24 h bucket → 429; full global bucket → 429 with both per-IP buckets unchanged; a per-IP rejection does not consult the global bucket; IPv6 /64 sharing; key shape and hashed IP; each rejection logs its tier and neither the IP nor its hash (`ListAppender`); NoOp limiter admits

## 4. Backend: guest feed

- [x] 4.1 `JdbcPostsGuestRepository` in `:infra:supabase`: `visible_posts` + `visible_users`, `effectivePrivateSql` exclusion, shared reply-count and edited expressions, `LIMIT 10`, `@AllowMissingBlockJoin` with the no-viewer reason
- [x] 4.2 `TimelineReadRateLimiter`: guest pre-check and post-increment on the `jti` key through `tryAcquireByKey`
- [x] 4.3 `guest/GuestTimelineRoutes.kt`: route, service with the 5-second single-flight page, `GuestPostDto`, response body; wiring in `Application.kt`
- [x] 4.4 Tests (`JdbcPostsGuestRepositoryTest`, database, with a visible control post in every "absent" case; `GuestTimelineRoutesTest` with a fake repository and a fresh service per case): 10 newest of 12; stable order for equal `created_at` (ids compared unsigned, as Postgres does); `cursor` and unknown params ignored; empty feed; shadow-banned, auto-hidden, deleted post, deleted account, Premium-private and flip-window authors absent; Free author with opt-in and lapsed author after the window present; reply count skips hidden repliers
- [x] 4.5 Tests (wire shape): exact key set for a plain post; `editedAt` when set; raw body holds no author UUID, coordinate key, distance key, like key or photo
- [x] 4.6 Tests (cap): cap reached → `upsell.hard`, no query; a 10-post page takes 10 slots and adds no `upsell`; fourth full page refused; empty page takes one slot; tokens are independent; signed-in bucket scopes never acquired; NoOp limiter admits
- [x] 4.7 Tests (`GuestTimelineServiceTest`, shared page): concurrent and repeated reads run one query; an auto-hidden post disappears after the copy expires (injected clock); a cancelled or failed first load leaves the waiting readers with a page
- [x] 4.8 Test (`private-profile` delta): the signed-in Global feed returns a private author's post to a non-follower while the guest feed does not
- [x] 4.9 Test (`global-timeline` delta): the signed-in route answers 401 with code `token_revoked` without a token and with a guest token; existing signed-in Global tests stay green unchanged

## 5. Mobile: data

- [x] 5.1 `data/guest/`: API client on `HttpClientFactory.createUnauthenticated`, DTOs copied from the Kotlin wire, repository with a sealed outcome (posts, hourly cap, network limited, error)
- [x] 5.2 `GuestTokenStore` interface with an Android `SharedPreferences` and an iOS `NSUserDefaults` actual; Koin bindings
- [x] 5.3 Tests (common, MockEngine): token requested once and reused; stored token skips issuance; 401 → one new token and one retry, new token stored; repeated 401 stops after one session and two feed requests; 401 and then 429 on issuance → network limited, old token dropped; 429 on issuance → network limited with no feed request; each status maps to one outcome; no `Bearer` on guest calls
- [x] 5.4 Tests: the Android (Robolectric) and iOS (`iosTest`) token stores survive a new instance

## 6. Mobile: guest home

- [x] 6.0 Mockup board first: frames 21 (guest home) and 22 (login wall) in `nearyou-screens-mockup.html`, and the list in `dev/mockups/README.md`
- [x] 6.1 `GuestHomeRoute` with serializer registration, `isAuthRoute()`, the cold-start branch in `appEntryProvider`, and the stored-session check on resume
- [x] 6.2 Share the shell chrome: make `HomeBrandTopBar` `internal`, extract the bottom bar, the tab row and the composer button into shared composables in the same files, and add the optional `footer` slot to `PostFeedList`
- [x] 6.3 `GuestFeedViewModel` with one sealed state and a pure projection
- [x] 6.4 `GuestHomeScreen` (the one `Scaffold`), the feed content with all six states and the end-of-feed button
- [x] 6.5 `GuestWallAction` and `LoginWallSheet`; wire all eleven triggers
- [x] 6.6 `SignInScreen`: optional `BackNavigationIcon`, shown only when an entry is below it
- [x] 6.7 Strings in `:shared:resources` (one title per action, sheet body and buttons, end-of-feed, network limited, empty) (the catalog test compares the whole catalog, so it needs no edit)
- [x] 6.8 Tests (common): state projection; refresh keeps content; a capped and a failed refresh replace the list; two quick gestures send one request; retry; `GuestHomeRoute` serialization round trip; never captured for re-auth
- [x] 6.9 Tests (Robolectric `GuestHomeScreenTest`, added to the Release-variant exclude): first open state; each of the eleven triggers shows its own title, with no selection change and no request; closing (button and system back) keeps posts and scroll position, with a feed long enough to scroll; primary button opens sign-in and the sheet stays closed after returning; login button at the end of the feed and in the empty, cap, network-limited and error states; no kebab, send or ad; sheet survives recreation; no authenticated side effects (recording fakes bound for push, notifications, ads, chat and permissions receive no call)
- [x] 6.10 Tests (routing): `RootRouterScreenTest` and `RootRouterFlowIosTest` for the new unauthenticated branch, including after a banned sign-in, without a consent check, and after process death at the age gate; sign-in back control shown and hidden; a stored session moves the guest home to home, both after back and after a restored back stack; back from sign-in does not reload the feed. Signed-in cases assert the back stack, because "Beranda" is now on both homes
- [x] 6.11 iOS flow test `GuestHomeFlowIosTest`
- [x] 6.12 Source guard: one `Scaffold` under `screens/guest/`, no `Scaffold` or `TopAppBar` in the feed content; no hardcoded strings

## 7. Docs

- [x] 7.1 `docs/05`: guest flow as built (no attestation yet, #714; the client renews an expired token itself), the "guest access is deferred" and "Layers 1 / 3 / 4 remain future work" lines, issuance table (60 and 300 until #714, then 10 and 50 again) and key names, tier 1c deferred, no compound per-minute limit, `jti` key name, token not cleared at sign-in, Supabase third-party-auth note
- [x] 7.2 `docs/02` status line and login-wall list (opening a post included), `docs/03` first-open, login-wall and shared-network error text, the `GlobalTimelineService` KDoc, `docs/01` read-limit note (the soft cap is one page), `docs/08` items 24 and 25 and the key-format test line
- [x] 7.3 `docs/06` § Known Leak Surfaces: a row for the guest feed as a moderation hint
- [x] 7.4 `docs/11` § 2.6: the unauthenticated client and its two callers; the login-wall bottom sheet
- [x] 7.5 At archive, refresh the Purpose text of `global-timeline`, `timeline-read-rate-limit` and `mobile-global-timeline` (guest access "deferred"), `private-profile` (listed gates), `auth-jwt` (revocation check on "every" request) and `mobile-design-system` (the only `Scaffold`), and write real Purpose texts for `guest-global-feed` and `mobile-guest-browse`

## 8. Verify and ship

- [x] 8.1 Local gate on fresh containers (docs/13 §5), mobile unit tests in both variants, iOS simulator tests and framework link
- [x] 8.2 Four-lens code review in two waves; apply fixes; update the review line in the PR body
- [x] 8.3 Local end-to-end run on Android against a local backend: first open, every wall trigger, both sheet buttons by a real touch (Robolectric cannot deliver one to the sheet), end-of-feed button, hourly cap, blocked network, sign-in and back, rotation (no request), kill and relaunch (no second session request), large font, TalkBack on the sheet, dark theme; before/after evidence
- [x] 8.4 Staging branch deploy and smoke: session issuance, guest feed, guest token refused elsewhere, hourly cap, the issuance limit over one connection (proves the key uses the real client address behind Cloudflare; blocks that network for guests for up to an hour), and the app against staging
- [x] 8.5 Archive on the same PR; the merge waits for green CI

## 9. Operator decisions 6 and 7

- [x] 9.1 Remember a refused sign-up (`403`) on the device; a successful sign-in clears it. Cold start without a session then opens the sign-in screen, and the guest home leaves the back stack when the sign-in screen shows again
- [x] 9.2 Specs (`mobile-guest-browse`, `mobile-auth-signin`, `mobile-age-gate`) and tests for 9.1: both stores, the sign-up and sign-in paths, cold start, back from the age gate
- [x] 9.3 Docs: the guest limit on the block promise in `docs/02`, a row in `docs/06` § Known Leak Surfaces, and both risks in `design.md`
