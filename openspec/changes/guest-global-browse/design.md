## Context

The app has no guest path. `RootRouterScreen` sends a user without a stored token to `SignInRoute`, and all three timeline routes sit behind the user JWT realm. The specs `global-timeline` and `timeline-read-rate-limit` each carry an explicit "guest is not wired" requirement that a later change has to modify. This is that change.

`docs/05-Implementation.md` § Layer 1 designs the guest flow around an attestation-gated token. Attestation itself was taken out of current scope by the operator on 2026-12-03, and the device fingerprint ships with it (`docs/06`), so this change builds the flow without those two parts and records them as a deferred requirement.

## Goals / Non-Goals

**Goals:**

- A new user sees real posts on first open, with no account and no permission prompt.
- The unauthenticated read cannot reveal anything the signed-in feed hides, cannot be paged, and is bounded per token and per network.
- Every gated action leads to the login wall, and signing in lands on the normal home.

**Non-Goals:**

- Device attestation and fingerprint limits (deferred requirement, #714).
- Guest access to post detail, profiles, Nearby, Following, or search.
- Feed caching, a guest kill switch, or guest analytics events.
- Web or admin surfaces.

## Cross-layer scope

| Layer | Scope |
|---|---|
| Backend | Full: issuance, limits, realm, feed |
| Mobile (Android + iOS) | Full: guest home, states, login wall, token lifecycle |
| Admin | None. The change adds no new entity, report type, or operator action; guest reads appear only in Redis counters |
| Attestation | Deferred in `guest-global-feed` (docs/12 §3 categories (c) and (d), #714) |

## Operator decisions

Decided by the operator on 2026-12-15, all as recommended. The operator was also told that guests browse before the 18+ check and raised no objection.

| # | Question | Decision |
|---|---|---|
| 1 | Guest identity | Anonymous 24 h token, so each phone has its own hourly cap |
| 2 | Issuance per network | 60 per hour and 300 per 24 h (`docs/05` says 10 and 50) |
| 3 | Guest post fields | Display name, username, city, text, time, reply count, edited label, photo |
| 4 | Authors with a private profile | Hidden from guests |
| 5 | Login wall form | Bottom sheet that names the action |

On decision 2: the documented 10 per hour assumed a fingerprint exception for shared networks. Without the fingerprint, the eleventh phone behind one carrier or campus address would be locked out, so the numbers are raised until #714 lands. #714 brings the documented 10 and 50 back together with that exception.

## Decisions

### D1. A separate guest route, not a second realm on the authenticated route

`GET /api/v1/guest/timeline/global` has its own realm, service, query and DTO. The authenticated route is untouched, so its "401 without a token" contract keeps holding and no viewer-dependent code has to handle a missing viewer.

*Alternative:* accept both principals on `/api/v1/timeline/global`. Rejected: one handler with a nullable viewer is how a block filter or a field gets dropped by accident.

### D2. Guest token: RS256 with the existing key, `scope = "guest"`, `jti`, no `sub`

`JwtIssuer.issueGuestToken()` sets `kid`, `iat`, `exp` (24 h), `scope`, and a random UUID `jti`. It carries no `sub` and no `token_version`.

The realms are separated twice:

- **Scheme.** The guest realm accepts only the `Guest` authorization scheme; the user and appeal realms accept only `Bearer`.
- **Claims.** The guest realm requires `scope == "guest"` and a UUID `jti`. The other realms already reject a token without `sub` and `token_version`.

The guest realm performs no database read. There is no revocation list: the token grants only a public page and expires in 24 h.

### D3. The soft cap is structural

The endpoint returns at most 10 posts and has no cursor and no `nextCursor` field. "10 per session" therefore needs no counter and no `X-Session-Id`. It also bounds scraping: however many tokens a client collects, it sees only the latest 10 public posts.

### D4. The hard cap reuses the shipped read limiter

`TimelineReadRateLimiter` gains a guest pre-check and post-increment on `{scope:rate_timeline_rolling_guest}:{jti:<jti>}`, 30 per 1 h sliding, through `tryAcquireByKey`. Same order as signed-in reads: pre-check, query, then best-effort increments for the remaining posts. At the cap the response is HTTP 200 with no posts and `upsell.hard = true`, and the query does not run.

What uses the counter, with full 10-post pages:

| Event | Slots |
|---|---|
| First open, or reopening the app after it was closed | 10 |
| Pull-to-refresh, or a retry that succeeds | 10 |
| A feed read that finds no posts | 1 |
| Coming back from the sign-in screen, rotating, opening or closing the login wall | 0 (no request) |

So a guest gets three full loads per rolling hour. What they see:

- **After the 10th post:** the button "Login untuk lihat lebih banyak". This shows on every load and uses no slot.
- **On the fourth load within the hour:** the limit message with a login button replaces the list. The feed works again as the oldest slots leave the hour window.

`docs/05` also lists a 100-requests-per-minute limit on token plus IP. It is not built: every request already takes a slot in the 30-slot bucket, so one token causes at most 30 queries per hour, and past the cap a request costs one Redis call with or without the extra limiter. `docs/05` is amended.

### D5. Issuance limiter, in this order

1. `{scope:rate_guest_issue}:{ip:<hash>}`: 60 per 1 h
2. `{scope:rate_guest_issue_sustained}:{ip:<hash>}`: 300 per 24 h
3. `{scope:rate_guest_issue_global}:{global:1}`: 10,000 per 1 min

All three slide. The IP value is `rateLimitIpHash(call.clientIp)`, so an IPv6 client is bucketed by /64. Per-IP tiers come first so that a blocked network does not use up the global budget. The 24 h tier avoids a `_day` scope because it is an abuse window, not a user quota with a midnight reset (precedent: the admin login lockout). The limiter runs before anything else in the handler and fails soft without Redis, like every shipped limiter.

**The fingerprint limit in `docs/05` (tier 1c, 5 per hour) is deferred with attestation, not shipped as best effort.** The value comes from the client. Without attestation a script sends a new one per request and gets a fresh bucket each time, while an honest phone already needs only one token per 24 h. It would also collect a device identifier before any consent, for no protection. Until #714 the endpoint reads no body, so a sent or a missing fingerprint makes no difference.

### D6. Guest query: views only, one arm

`FROM visible_posts` joined to `visible_users`, minus effective-private authors through the shared `effectivePrivateSql` fragment, ordered by `(created_at, id)` descending, `LIMIT 10`. The reply counter and the edited marker reuse the signed-in expressions.

- No `user_blocks` filter and no like join: there is no viewer. The literal carries `@AllowMissingBlockJoin` with that reason, the sanctioned mechanism.
- Reading the author from `visible_users` instead of raw `users` avoids a raw-read exemption. One visible difference: posts of deleted accounts ("Akun Dihapus") appear for signed-in users but not for guests. That errs on the private side.

### D7. Guest wire shape is its own DTO

`GuestPostDto` is a separate class, not `GlobalPostDto` with nulls, so a field added later to the signed-in DTO cannot leak to guests. The shared keys keep the names and casing of `GlobalPostDto` (docs/12 §4).

### D8. Mobile: a separate `GuestHomeRoute`, not a flag on the shell

`AppShellScreen` starts push registration, the unread badge and ads, and injects report, block and chat flows. None may run for a guest. The guest home is therefore its own screen that reuses the visual pieces: the brand top bar, the section items, the feed tab and `PostFeedList`. Those private composables become `internal`; nothing is copied.

`PostFeedList` gets one optional `footer` slot for the end-of-feed login button.

### D9. Login wall is local UI state in the guest shell

A nullable saved enum, `GuestWallAction`, drives one `ModalBottomSheet`. Each action maps to its own title string. "Masuk" pushes `SignInRoute` on top of `GuestHomeRoute`, so back returns to the feed that is already loaded. A successful sign-in clears the stack to `HomeRoute`, as it does today.

### D10. The device keeps the guest token

The token is persisted in plain preferences (Android `SharedPreferences`, iOS `NSUserDefaults`), the same pattern as the first-send one-shot. Keeping it matters in two ways: a restart does not reset the hourly cap, and it does not spend another issuance from a shared network.

Plain storage is acceptable because the token is anonymous and opens only a public page. It is never mixed with `SecureTokenStore`, which holds account credentials. On a 401 the client drops the token, requests one new one, and retries once. It is not cleared at sign-in: the signed-in client never sends it.

### D11. Guest calls use the unauthenticated HTTP client

`HttpClientFactory.createUnauthenticated` has no bearer plugin, so a guest call can neither attach an account token nor trigger a session invalidation.

## Standards conformance

Builds on these docs/11 § Pattern Registry patterns, with no deviation and no new pattern:

- **State holder:** an entry-scoped ViewModel with one `StateFlow<UiState>`, a sealed state and a pure projection.
- **Navigation:** a `@Serializable` `NavKey` registered in `AppNavSerialization.kt`, with navigation lambdas wired in `appEntryProvider`.
- **Data layer:** API client, then repository, then a sealed outcome; DTO names copied from the Kotlin wire.
- **Backend layering:** route, service, repository; the DTO lives with the route; JDBC runs on the pool-bounded dispatcher.
- **Rate limiting:** the shared `RateLimiter` with hash-tag keys.
- **Copy:** CMP Resources in Bahasa Indonesia.

## Risks / Trade-offs

- **Public read of user content.** → The query reads only the moderation-safe views, hides private authors, and returns a dedicated DTO without ids or coordinates. Tests assert the exact key set.
- **No attestation, so a script can obtain tokens.** → Bounded by D3: more tokens do not reveal more posts. Per-network and global limits bound the load. #714 tracks the rest.
- **Shared networks hit the per-IP limit.** → Raised numbers, a token kept for 24 h, and a message that tells the user to change network or log in.
- **Redis unavailable.** → Limits are admitted, matching every shipped limiter. The feed query stays a 10-row index read.
- **The client IP can be forged by bypassing Cloudflare while the origin check is off.** → An existing limitation for every IP-keyed limiter (`docs/05` § Client IP Extraction). The global tier always holds.
- **Guests browse before the age check.** → As documented: the 18+ gate runs at signup. Posts are already moderated for an 18+ audience, and the operator was told.
- **Future Supabase third-party auth would trust this key.** → A guest token has no `role` and no `sub`, so it maps to the anonymous role, which has no grants. The migration note in `docs/05` gets a line about this.

## Migration Plan

1. The backend deploys first with both new routes. Old app versions do not call them.
2. The new app version needs the backend routes. If they are missing, the guest home shows the retryable error state and its login button still works.
3. Rollback: revert the commit. No schema or stored data is involved, and tokens expire within 24 h.

## Open Questions

None.
