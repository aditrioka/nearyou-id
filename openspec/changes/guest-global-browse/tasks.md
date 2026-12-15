## 1. Gate before code

- [x] 1.1 Operator decisions in `design.md` § Operator decisions (2026-12-15, all as recommended)
- [ ] 1.2 Re-check the preflight report; rebase on `origin/main`

## 2. Backend: token and realm

- [ ] 2.1 `JwtIssuer.issueGuestToken()`: RS256 with `kid`, `scope = "guest"`, random UUID `jti`, 24 h, no `sub` / `token_version`
- [ ] 2.2 `AUTH_PROVIDER_GUEST` realm in `AuthPlugin.kt`: `Guest` scheme only, `scope` and `jti` checks, `GuestPrincipal(jti)`, no database read, shared 401 body; register it in `installAuth`
- [ ] 2.3 Tests (`GuestRealmTest`): valid guest token reads no `users` row; guest token on a user and an appeal route as `Bearer` and as `Guest` → 401; guest token as `Bearer` on the guest route → 401; user and appeal tokens on the guest route in both schemes → 401; expired, foreign-key, missing-`jti` and non-UUID-`jti` → 401
- [ ] 2.4 Test (`JwtIssuer`): exact claim set, 24 h lifetime, two tokens have different `jti`

## 3. Backend: session issuance

- [ ] 3.1 `guest/GuestSessionRateLimiter.kt`: the three tiers in order (modelled on `AuthRateLimiter`), on the bounded dispatcher, releasing the per-IP slots on a global rejection and logging each rejection without the IP
- [ ] 3.2 `guest/GuestSessionRoutes.kt`: `POST /api/v1/guest/session`, limiter first, 200 body, 429 with `Retry-After`
- [ ] 3.3 Tests: issued without body or header (also the negative guards for #714: no attestation payload needed, a sent fingerprint has no effect); 61st in an hour → 429 with positive `Retry-After` and no token; full 24 h bucket → 429; full global bucket → 429 with both per-IP buckets unchanged; a per-IP rejection does not consult the global bucket; IPv6 /64 sharing; key shape and hashed IP; NoOp limiter admits

## 4. Backend: guest feed

- [ ] 4.1 `JdbcPostsGuestRepository` in `:infra:supabase`: `visible_posts` + `visible_users`, `effectivePrivateSql` exclusion, shared reply-count and edited expressions, `LIMIT 10`, `@AllowMissingBlockJoin` with the no-viewer reason
- [ ] 4.2 `TimelineReadRateLimiter`: guest pre-check and post-increment on the `jti` key through `tryAcquireByKey`
- [ ] 4.3 `guest/GuestTimelineRoutes.kt`: route, service with the 5-second single-flight page, `GuestPostDto`, response body; wiring in `Application.kt`
- [ ] 4.4 Tests (`GuestTimelineServiceTest`, database): 401 without a token; 10 newest of 12; stable order for equal `created_at`; `cursor` and unknown params ignored; empty feed; shadow-banned, auto-hidden, deleted post, deleted account, Premium-private and flip-window authors absent; Free author with opt-in and lapsed author after the window present; reply count skips hidden repliers
- [ ] 4.5 Tests (wire shape): exact key set for a plain post; `imageUrl` and `editedAt` when set; raw body holds no author UUID, coordinate key, distance key or like key
- [ ] 4.6 Tests (cap): cap reached → `upsell.hard`, no query; a 10-post page takes 10 slots and adds no `upsell`; fourth full page refused; empty page takes one slot; tokens are independent; signed-in bucket scopes never acquired; NoOp limiter admits
- [ ] 4.7 Tests (shared page): concurrent and repeated reads run one query; an auto-hidden post disappears after the copy expires; a failed load is not kept
- [ ] 4.8 Test (`private-profile` delta): the signed-in Global feed returns a private author's post to a non-follower while the guest feed does not
- [ ] 4.9 Test (`global-timeline` delta): the signed-in route answers 401 with code `token_revoked` without a token and with a guest token; existing signed-in Global tests stay green unchanged

## 5. Mobile: data

- [ ] 5.1 `data/guest/`: API client on `HttpClientFactory.createUnauthenticated`, DTOs copied from the Kotlin wire, repository with a sealed outcome (posts, hourly cap, network limited, error)
- [ ] 5.2 `GuestTokenStore` interface with an Android `SharedPreferences` and an iOS `NSUserDefaults` actual; Koin bindings
- [ ] 5.3 Tests (common, MockEngine): token requested once and reused; stored token skips issuance; 401 → one new token and one retry, new token stored; repeated 401 stops after one session and two feed requests; 429 on issuance → network limited with no feed request; each status maps to one outcome; no `Bearer` on guest calls
- [ ] 5.4 Test (Robolectric): the Android token store survives a new instance

## 6. Mobile: guest home

- [ ] 6.0 Mockup board first: frames 21 (guest home) and 22 (login wall) in `nearyou-screens-mockup.html`, and the list in `dev/mockups/README.md`
- [ ] 6.1 `GuestHomeRoute` with serializer registration, `isAuthRoute()`, and the cold-start branch in `appEntryProvider`
- [ ] 6.2 Share the shell chrome: make `HomeBrandTopBar` and `HomeFeedTab` `internal`, extract the bottom bar and the composer button into shared composables, and add the optional `footer` slot to `PostFeedList`
- [ ] 6.3 `GuestFeedViewModel` with one sealed state and a pure projection
- [ ] 6.4 `GuestHomeScreen` (the one `Scaffold`), the feed content with all six states and the end-of-feed button
- [ ] 6.5 `GuestWallAction` and `LoginWallSheet`; wire all eleven triggers
- [ ] 6.6 `SignInScreen`: optional `BackNavigationIcon`, shown only when an entry is below it; back (control and system) ignored while a sign-in is in flight
- [ ] 6.7 Strings in `:shared:resources` (one title per action, sheet body and buttons, end-of-feed, network limited, empty); update the catalog test
- [ ] 6.8 Tests (common): state projection; refresh keeps content; retry; `GuestHomeRoute` serialization round trip; never captured for re-auth
- [ ] 6.9 Tests (Robolectric `GuestHomeScreenTest`, added to the Release-variant exclude): first open state; each of the eleven triggers shows its own title, with no selection change and no request; closing keeps posts and scroll position; primary button opens sign-in; login button at the end of the feed and in the empty, cap, network-limited and error states; no kebab, send or ad; sheet survives recreation; no authenticated side effects (a Koin graph without those bindings still composes)
- [ ] 6.10 Tests (routing): `RootRouterScreenTest` and `RootRouterFlowIosTest` for the new unauthenticated branch, including after a banned sign-in, without a consent check, and after process death at the age gate; sign-in back control shown and hidden; back ignored while a sign-in is in flight, which then lands on home; back from sign-in does not reload the feed
- [ ] 6.11 iOS flow test `GuestHomeFlowIosTest`
- [ ] 6.12 Source guard: one `Scaffold` under `screens/guest/`; no hardcoded strings

## 7. Docs

- [ ] 7.1 `docs/05`: guest flow as built (no attestation yet, #714; the client renews an expired token itself), the "guest access is deferred" and "Layers 1 / 3 / 4 remain future work" lines, issuance table (60 and 300 until #714, then 10 and 50 again) and key names, tier 1c deferred, no compound per-minute limit, `jti` key name, token not cleared at sign-in, Supabase third-party-auth note
- [ ] 7.2 `docs/02` status line and login-wall list (opening a post included), `docs/03` first-open, login-wall and shared-network error text, the `GlobalTimelineService` KDoc, `docs/01` read-limit note (the soft cap is one page), `docs/08` items 24 and 25 and the key-format test line
- [ ] 7.3 `docs/06` § Known Leak Surfaces: a row for the guest feed as a moderation hint
- [ ] 7.4 `docs/11` § 2.6: the unauthenticated client and its two callers; the login-wall bottom sheet
- [ ] 7.5 At archive: refresh the Purpose text of `global-timeline`, `timeline-read-rate-limit` and `mobile-global-timeline`, which say guest access is deferred

## 8. Verify and ship

- [ ] 8.1 Local gate on fresh containers (docs/13 §5), mobile unit tests in both variants, iOS simulator tests and framework link
- [ ] 8.2 Four-lens code review in two waves; apply fixes; update the review line in the PR body
- [ ] 8.3 Local end-to-end run on Android against a local backend: first open, every wall trigger, end-of-feed button, hourly cap, blocked network, sign-in and back, dark theme; before/after evidence
- [ ] 8.4 Staging branch deploy and smoke: session issuance, guest feed, guest token refused elsewhere, hourly cap, and the app against staging
- [ ] 8.5 Archive on the same PR; CI green
