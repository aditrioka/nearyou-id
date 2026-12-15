## Context

The app has no guest path. `RootRouterScreen` sends a user without a stored token to `SignInRoute`, and all three timeline routes sit behind the user JWT realm. The specs `global-timeline` and `timeline-read-rate-limit` each carry an explicit "guest is not wired" requirement that a later change has to modify. This is that change.

`docs/05-Implementation.md` § Layer 1 designs the guest flow around an attestation-gated token. Attestation itself was taken out of current scope by the operator on 2026-12-03, and the device fingerprint ships with it (`docs/06`), so this change builds the flow without those two parts and records them as a deferred requirement.

## Goals / Non-Goals

**Goals:**

- A new user sees real posts on first open, with no account and no permission prompt.
- The unauthenticated read returns no post that a signed-in stranger could not see, cannot be paged, and is bounded per token and per network.
- Every gated action leads to the login wall, and signing in lands on the normal home.

**Non-Goals:**

- Device attestation and fingerprint limits (deferred requirement, #714).
- Guest access to post detail, profiles, Nearby, Following, or search.
- A guest kill switch or guest analytics events.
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
| 3 | Guest post fields | Display name, username, city, text, time, reply count, edited label. No photo: decide again when image upload launches |
| 4 | Authors with a private profile | Hidden from guests |
| 5 | Login wall form | Bottom sheet that names the action |
| 6 | Guest reading after a refused sign-up | The app remembers the refusal on the device and opens on the sign-in screen. A successful sign-in or a reinstall clears it. It applies to every refusal, and the app never shows which reason it was |
| 7 | Blocking and guests | Accepted limit: a blocked person who signs out can read public posts. Only a private profile hides them from guests |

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

The endpoint returns at most 10 posts and has no cursor and no `nextCursor` field. "10 per session" therefore needs no counter and no `X-Session-Id`. It also rules out reading history: however many tokens a client collects, each read shows only the latest 10 public posts. It does not stop continuous collection (see Risks).

### D4. The hard cap reuses the shipped read limiter

`TimelineReadRateLimiter` gains a guest pre-check and post-increment on `{scope:rate_timeline_rolling_guest}:{jti:<jti>}`, 30 per 1 h sliding, through `tryAcquireByKey`. Same order as signed-in reads: pre-check, query, then best-effort increments for the remaining posts. At the cap the response is HTTP 200 with no posts and `upsell.hard = true`, and the feed is not read. One request can overshoot by 9 posts; reads sent in parallel can all pass the pre-check, so the worst case is 30 concurrent reads per token, as for signed-in callers.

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

`docs/05` also lists a 100-requests-per-minute limit on token plus IP. It is not built: every request already takes a slot in the 30-slot bucket, so one token causes at most 30 feed reads per hour, and past the cap a request costs one Redis call with or without the extra limiter. `docs/05` is amended.

### D5. Issuance limiter, in this order

1. `{scope:rate_guest_issue}:{ip:<hash>}`: 60 per 1 h
2. `{scope:rate_guest_issue_sustained}:{ip:<hash>}`: 300 per 24 h
3. `{scope:rate_guest_issue_global}:{global:1}`: 10,000 per 1 min

All three slide. The IP value is `rateLimitIpHash(call.clientIp)`, so an IPv6 client is bucketed by /64. Per-IP tiers come first so that a blocked network does not use up the global budget. The 24 h tier avoids a `_day` scope because it is an abuse window, not a user quota with a midnight reset (precedent: the admin login lockout). The limiter runs before anything else in the handler, on the bounded dispatcher because the Redis calls block, and fails soft without Redis, like every shipped limiter.

When tier 3 rejects, the slots just taken in tiers 1 and 2 are handed back with `releaseMostRecent` (precedent: the admin login throttle). Its `userId` argument is log context only, and a guest has none, so the all-zero UUID is passed; the interface stays as it is. Otherwise retries during a global block would use up a shared network's 24 h allowance. Each rejection logs `event=guest_issue_throttled tier=<hour|day|global>` without the IP.

**The fingerprint limit in `docs/05` (tier 1c, 5 per hour) is deferred with attestation, not shipped as best effort.** The value comes from the client. Without attestation a script sends a new one per request and gets a fresh bucket each time, while an honest phone already needs only one token per 24 h. It would also collect a device identifier before any consent, for no protection. Until #714 the endpoint reads no body, so a sent or a missing fingerprint makes no difference.

### D6. Guest query: views only, one arm

`FROM visible_posts` joined to `visible_users`, minus effective-private authors through the shared `effectivePrivateSql` fragment, ordered by `(created_at, id)` descending, `LIMIT 10`. The reply counter and the edited marker reuse the signed-in expressions.

- No `user_blocks` filter and no like join: there is no viewer. The literal carries `@AllowMissingBlockJoin` with that reason, the sanctioned mechanism.
- Reading the author from `visible_users` instead of raw `users` avoids a raw-read exemption. One visible difference: posts of deleted accounts ("Akun Dihapus") appear for signed-in users but not for guests. That errs on the private side.

The page is the same for every guest, so the service keeps it in memory for 5 seconds and loads it at most once at a time per instance. Database load from guests is then one small query per 5 seconds per instance, whatever the traffic and whether or not Redis is up. The cost: a hidden, deleted or newly private post can stay visible to guests for up to 5 more seconds.

### D7. Guest wire shape is its own DTO

`GuestPostDto` is a separate class, not `GlobalPostDto` with nulls, so a field added later to the signed-in DTO cannot leak to guests. The shared keys keep the names and casing of `GlobalPostDto` (docs/12 §4).

### D8. Mobile: a separate `GuestHomeRoute`, not a flag on the shell

`AppShellScreen` starts push registration, the unread badge and ads, and injects report, block and chat flows. None may run for a guest. The guest home is therefore its own screen that reuses the visual pieces: the brand top bar, the section items, the feed tab and `PostFeedList`. The top bar becomes `internal`. The bottom bar, the tab row and the composer button are inline today, so they are first extracted into `internal` composables in the same files. Nothing is copied.

`PostFeedList` gets one optional `footer` slot for the end-of-feed login button.

### D9. Login wall is local UI state in the guest shell

A nullable saved enum, `GuestWallAction`, drives one `ModalBottomSheet`. Each action maps to its own title string. "Masuk" pushes `SignInRoute` on top of `GuestHomeRoute`, so back returns to the feed that is already loaded. A successful sign-in clears the stack to `HomeRoute`, as it does today.

Until now the sign-in screen was always the only entry, so back left the app. With an entry below it, back during a sign-in would pop the screen and cancel its ViewModel after the tokens are stored but before navigation. So whenever the guest home is the resumed screen, a stored session sends the app to `RootRoute`. If the app is killed at that point instead, it comes back on the sign-in screen, as it did before this change, and back from there runs the same check. Nav3 resumes an entry only after the pop has settled, so the check runs after a late token write.

*Alternative:* ignore back while a sign-in is in flight. Rejected: it can hold the user for a full request timeout.

Opening a post is gated too: reading a post with its replies needs a guest read path of its own, and `docs/05` limits guests to the Global list.

### D10. The device keeps the guest token

The token is persisted in plain preferences (Android `SharedPreferences`, iOS `NSUserDefaults`), the same pattern as the first-send one-shot. Keeping it matters in two ways: a restart does not reset the hourly cap, and it does not spend another issuance from a shared network.

Plain storage is acceptable because the token is anonymous and opens only a public page. It is never mixed with `SecureTokenStore`, which holds account credentials. On a 401 the client drops the token, requests one new one, and retries once. It is not cleared at sign-in: the signed-in client never sends it.

### D11. Guest calls use the unauthenticated HTTP client

`HttpClientFactory.createUnauthenticated` has no bearer plugin, so a guest call can neither attach an account token nor trigger a session invalidation. It also has no automatic retry, on purpose: each feed request uses the hourly cap, so only the user retries.

### D12. A refused sign-up is remembered next to the guest token

The flag lives in the guest store (plain preferences), is set where `AuthRepository` maps `403` to `Blocked`, and is cleared where every new session starts. `RootRouterScreen` reads it on a cold start. The sign-in entry reads it when it is shown and drops the guest home below it, which covers back from the age gate. The guest home reads it each time it is resumed, next to the stored-session check (D9), which covers a refusal answered after the user went back.

*Alternative:* a callback from the age gate at the moment of the refusal. Rejected: the sign-in entry's check also covers a restored back stack, and it can be tested without driving the date picker.

## Standards conformance

Builds on these docs/11 § Pattern Registry patterns:

- **State holder:** an entry-scoped ViewModel with one `StateFlow<UiState>`, a sealed state and a pure projection.
- **Navigation:** a `@Serializable` `NavKey` registered in `AppNavSerialization.kt`, with navigation lambdas wired in `appEntryProvider`.
- **Data layer:** API client, then repository, then a sealed outcome; DTO names copied from the Kotlin wire.
- **Backend layering:** route, service, repository; the DTO lives with the route; JDBC and Redis calls run on the pool-bounded dispatcher.
- **Rate limiting:** the shared `RateLimiter` with hash-tag keys.
- **Copy:** CMP Resources in Bahasa Indonesia.

Two declared points, both added to docs/11 in this PR (task 7.4):

- **HTTP client (§ 2.6):** guest calls use `createUnauthenticated` instead of the shared bearer client. The appeal flow already does; § 2.6 gets a line that names both callers and the missing retry.
- **Bottom sheet:** the login wall is the app's first `ModalBottomSheet`. It is the Material 3 component as it comes, and the mockup board already uses a sheet in frame 9.

## Risks / Trade-offs

- **Public read of user content.** → The query reads only the moderation-safe views, hides private authors, and returns a dedicated DTO without the author id or coordinates. Tests assert the exact key set.
- **No attestation, so a script can obtain tokens and poll.** → D3 rules out reading history, not collecting new posts as they appear: one address can get 60 tokens an hour with three full pages each, which is one read every 20 seconds. A single token is enough while posting volume is low. Accepted: the same posts are open to anyone who signs up. #714 raises the cost.
- **An author can use the guest feed to check for moderation.** → The signed-in feeds show shadow-banned and auto-hidden authors their own posts; the guest feed does not, so a missing new post is a hint that needs no second account. Every public view has this property, and showing the post to guests would defeat the moderation. Recorded in `docs/06` § Known Leak Surfaces and reported to the operator.
- **Guest reads load the database.** → The 5-second shared page (D6) keeps it flat.
- **The global issuance tier can be kept full on purpose**, for example from one large IPv6 allocation, which blocks new guests but not existing tokens or signed-in users. → Accepted; sign-in stays available and Cloudflare sits in front.
- **Shared networks hit the per-IP limit.** → Raised numbers, a token kept for 24 h, and a message that tells the user to change network or log in.
- **Redis unavailable.** → Limits are admitted, matching every shipped limiter. The shared page keeps the database load flat.
- **The client IP can be forged by bypassing Cloudflare while the origin check is off.** → An existing limitation for every IP-keyed limiter (`docs/05` § Client IP Extraction). The global tier always holds.
- **Guests browse before the age check.** → As documented: the 18+ gate runs at signup. Posts are already moderated for an 18+ audience, and the operator was told.
- **A refused sign-up could go straight back to the guest feed.** → The device remembers the refusal (D12). A reinstall clears it; accepted.
- **A refusal is forgotten if the user leaves the age gate before it is answered.** → Leaving cancels the request, so the app never sees the `403`. The next attempt with that account is refused again and sets the flag. Accepted.
- **Guest readers queue while the database is down.** → One query runs at a time, so each reader waits for its turn or for its own request timeout. The queue uses at most one database connection, so guests cannot crowd out signed-in readers. Accepted.
- **A blocked person can sign out and read public posts.** → An anonymous reader has no account, so no block can apply. Before this change it took a second account. A private profile is the only way to hide posts from guests. Accepted by the operator and recorded in `docs/02` § Block User and `docs/06`.
- **Future Supabase third-party auth would trust this key.** → A guest token has no `role` and no `sub`, so it maps to the anonymous role, which has no grants. The migration note in `docs/05` gets a line about this.

## Migration Plan

1. The backend deploys first with both new routes. Old app versions do not call them.
2. The new app version needs the backend routes. If they are missing, the guest home shows the error state, which has retry and login buttons.
3. Rollback: revert the commit. No schema or stored data is involved, and tokens expire within 24 h.

## Open Questions

None.
