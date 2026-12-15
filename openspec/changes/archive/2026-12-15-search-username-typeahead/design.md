## Context

`premium-search` ships `GET /api/v1/search` (posts, Premium-only, 60/h, kill switch `search_enabled`). V13 created `users_username_trgm_idx` (GIN `gin_trgm_ops` on `users.username`) for the search query's `u.username % :query` clause. The mobile Cari surface (`SearchScreen` / `SearchViewModel` / `SearchFlow`) issues only that post search; `mobile-search` § "Username autocomplete is explicitly deferred" pins the gap to issue #252.

Usernames are lowercase `[a-z0-9_.]`: generated handles are up to 60 characters (`username-generation`), custom ones 3–30 (`premium-username-customization`).

No board frame covers the Cari surface (`dev/mockups/README.md` lists none), so the rows reuse the shipped follow-list identity row.

## Goals / Non-Goals

**Goals:**
- Suggest up to 5 people while the viewer types, and open the tapped profile.
- Keep every existing search rule: Premium-only, kill switch, shadow-ban / block / private gates.
- Never let typing spend the 60/h post-search budget.

**Non-Goals:**
- Filling the field with a tapped username (a tap opens the profile instead).
- Suggestions for Free viewers or guests.
- A suggestion cache, recent searches, or ranking by follow graph / activity.

## Layers (docs/12)

| Layer | In this change |
|---|---|
| Backend | `GET /api/v1/search/usernames` + its wire DTO. |
| Mobile | Suggestion block on the Cari surface, data seam, profile tap. |
| Admin | **N/A.** Read-only discovery with no moderation or ops use; the admin user lookup is a separate surface. No deferred layer. |

The suggestion row is a new read path for user identity (`user_id`, `username`, `display_name`, `is_premium`). It carries the same fields the follow-list rows already carry; no other path changes.

## Decisions

### D1 — One new route under the search feature, its own result type

`GET /api/v1/search/usernames?q=` lives in `SearchRoutes` next to `GET /api/v1/search`, served by a new `SearchService.suggestUsernames` and `SearchRepository.suggestUsernames`. It gets its own sealed `SuggestResult` (Success / InvalidQuery / KillSwitchActive / PremiumRequired / RateLimited) so the shipped post-search `Result` and its route `when` stay untouched. The kill-switch read is shared with `search` through one private helper.

Response `200 { "users": [ { "user_id", "username", "display_name", "is_premium" } ] }`, snake_case to match the rest of the search wire. `is_premium` is `subscription_status = 'premium_active'`, the follow-list rows' projection, so the badge matches everywhere a row renders.

Error envelopes reuse the search bodies byte-for-byte (`premium_required` + `upsell`, `rate_limited`, `search_disabled`); the guard failure is `400 {"error":"invalid_query"}`.

Alternatives: a `type=users` flag on `/search` would mix two response shapes on one route; a separate `users` feature would duplicate the search gates and kill switch.

### D2 — Query guard: a username-shaped prefix only

Normalize: NFKC → trim → drop one leading `@` → `lowercase(Locale.ROOT)`. Accept only `^[a-z0-9_.]{2,60}$`; reject anything else with `400 invalid_query` BEFORE the kill switch, Redis or the DB (search's ordering). A space, an emoji or a 61st character cannot be in a username, so such a query can never match and is not worth a slot. The lower bound 2 mirrors search's DoS reasoning; the upper bound 60 is the `VARCHAR(60)` ceiling.

### D3 — The query: prefix first, then trigram similarity

```sql
SELECT u.id, u.username, u.display_name,
       (u.subscription_status = 'premium_active') AS is_premium
  FROM visible_users u
 WHERE (u.username LIKE :prefix_pattern ESCAPE '\' OR u.username % :prefix)
   AND u.id <> :viewer_id
   AND u.id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
   AND u.id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
   AND (NOT <effectivePrivateSql("u")>
        OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = :viewer_id AND f.followee_id = u.id))
 ORDER BY (u.username LIKE :prefix_pattern ESCAPE '\') DESC,
          similarity(u.username, :prefix) DESC,
          u.username
 LIMIT 5
```

- **Why both predicates.** Trigram `%` alone misses short prefixes of long handles (`adi` vs `aditrioka_id` is well under 0.3), which is the main typeahead case. `LIKE 'adi%'` catches those; `%` keeps fuzzy matches (`aditrioak`). `gin_trgm_ops` supports both, so the planner BitmapOrs two scans of `users_username_trgm_idx`.
- **`_` is a LIKE wildcard and a username character**, so the prefix is escaped (`\` → `\\`, `%` → `\%`, `_` → `\_`) before appending `%`.
- **Threshold pinned:** `SET LOCAL pg_trgm.similarity_threshold = 0.3` in the same transaction, like `JdbcSearchRepository.search`.
- **Privacy:** `visible_users` (shadow-ban + soft-delete), the canonical bidirectional block pair, and the shared effective-private fragment with the follower exemption — the exact gate search applies to authors (`docs/02` § Search scope "users NOT private").
- **Never the viewer's own row** (`u.id <> :viewer_id`, added from the security review). `visible_users` drops a shadow-banned viewer's row, so returning self to everyone else would make typing your own handle a one-keystroke ban check. Excluding self for every viewer is the Following timeline's rule (no self arm, `docs/05`); nobody needs typeahead to find themselves.
- **Cost:** a 2-character prefix can match many rows, which are then sorted by `similarity`. Bounded by Premium-only access, the 300/h cap and `LIMIT 5`. Upgrade path if telemetry says so: a 3-character minimum or a btree `text_pattern_ops` prefix index.

### D4 — Own hourly bucket, 300/h

`SearchRateLimiter` gains a key-function parameter (default: the shipped `rate_search` key) and a `usernameSuggest(rateLimiter)` factory: cap 300, `Duration.ofHours(1)` sliding, key `{scope:rate_search_suggest}:{user:<uuid>}` (two hash-tag segments, `RedisHashTagRule`-conforming). Hourly Layer-2, so it is exempt from `computeTTLToNextReset` exactly like search's 60/h.

A typeahead fires once per typing pause; ~5 requests per searched name × 60 searches ≈ 300. Sharing the 60/h bucket would lock a user out of post search after a dozen names. A `429` on suggestions only hides the block on mobile.

### D5 — Mobile seam: `SearchFlow.suggestUsernames` + a best-effort outcome

- `SearchApiClient.suggestUsernames(prefix)` → `UsernameSuggestApiResult` (Success(body) / HttpError(status) / NetworkError).
- `SearchFlow.suggestUsernames(prefix): UsernameSuggestOutcome`, implemented by `SearchRepository`: `200` → `Suggestions(users)`; every other status and transport failure → `Unavailable`, with a status-only diagnostic (never the query). One `Unavailable` member is the deliberate contract: every failure renders the same (no block), and the post search beside it owns the visible error / gate / rate-limit / session states.
- `SearchQueryGuard.usernamePrefix(query): String?` mirrors D2 on the client (trim, one `@`, lowercase, `[a-z0-9_.]{2,60}`; no NFKC in commonMain — the server's NFKC stays authoritative).

### D6 — ViewModel: own debounce and job, previous list kept until replaced

- `onQueryChange` cancels `suggestJob` first. If the query yields a prefix, the viewer is not known Free and the post search is not rate limited, it launches `delay(300)` → `flow.suggestUsernames(prefix)` → `ensureActive()` → commit. Otherwise it clears the list (a rate-limited surface hides the block, so spending the 300/h bucket there buys nothing).
- 300 ms (vs the post search's 500 ms) so names show while the viewer is still composing; each keystroke cancels the previous job, so a stale answer never lands after a newer query.
- Between a keystroke and the next answer the previous list stays on screen (no flicker); a tap on it still opens a real profile.
- `onSubmit`, `retry`, `loadMore` and result taps do not touch suggestions, with two exceptions (from the general review). The on-entry tier reads `premium_active` only, while the server also admits `premium_billing_retry`. So when a keystroke skipped suggestions for a gate and the post search then answers `Results`, the VM fetches them for the current query. A confirmed purchase does the same, since the earlier answers were `403`. Neither waits for another keystroke.
- State stays inside the one `VmState` → `uiState` pipeline (docs/11 §2.2): `SearchScreenUiState.suggestions` is projected by the pure `visibleSuggestions(surface, suggestions)`, shown only when the surface is Loading / Results / EmptyResults / Error.

### D7 — Rendering

A block above the surface in a `Column`: a "Pengguna" label (`labelLarge`, `onSurfaceVariant`), up to 5 `UserRow`s, an `HorizontalDivider`, then the surface `Box` with `weight(1f)`. `UserRow` is extracted from the private `FollowListRow` into `ui/components/UserRow.kt` (avatar 44 dp, display name `titleSmall` Medium + `PremiumBadgeIcon`, `@username` via `post_card_handle`, a `trailing` slot the follow list fills with its `FollowToggle`). Rows are ≥ 48 dp, the whole row is the click target, and the `userId` is the navigation key only — never rendered. `animateContentSize()` smooths row-count changes. The block is capped at half the content height (`BoxWithConstraints` + `heightIn(max = maxHeight / 2)`), and the rows scroll inside it above a pinned divider, so at a large font scale or on a short screen the surface below (and its retry or upsell control) keeps at least half.

`SearchScreen` gains a hoisted `onOpenProfile(userId)`; `AppEntryProvider` pushes `ProfileRoute(userId)` (the follow-list precedent). The screen stays navigation-free.

### Standards conformance

- **Backend layering (docs/11 §3.1):** route parses + authenticates + responds; service owns gates; repository owns SQL; DTOs live with the routes.
- **JDBC (docs/11 §3.2):** one connection + one transaction per call on the injected DB dispatcher; the limiter call runs on it too.
- **Rate limit (docs/11 §3.3, invariants):** the shared Redis-backed `RateLimiter`, hash-tagged key, hourly (no `computeTTLToNextReset`).
- **Invariants:** `visible_users` only, bidirectional block exclusion, effective-private gate, no coordinate, no `clientIp`.
- **Mobile data (docs/11 §2.6):** ApiClient → Repository (`SearchFlow`) → ViewModel; sealed outcome at the repository boundary; no exception crosses into the VM.
- **State (docs/11 §2.2):** the one `uiState`; suggestions are a projected field, not a second flow.
- **Components (docs/11 §2.1):** `UserRow` moves to `ui/components/` because it now has two screens; no second row pattern.
- **No Pattern Registry amendment.**

## Risks / Trade-offs

- **[Private accounts are not discoverable by name to non-followers]** Consistent with search and docs/02; a private user is still reachable through follow lists, chats and their posts' followers. Flipping it is removing one clause.
- **[2-character prefix cost]** See D3; capped by Premium + 300/h + `LIMIT 5`.
- **[Stale list for up to ~300 ms + RTT]** Accepted (D6); every row opens a valid profile.
- **[A Free viewer whose on-entry read failed]** Their suggestion request gets `403` → hidden; the post search's gate shows the upsell.
