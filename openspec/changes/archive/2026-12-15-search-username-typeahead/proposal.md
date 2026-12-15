## Why

`docs/03` § Search UX specifies username autocomplete as the user types ("Autocomplete: username from the top 5 results (pg_trgm)"). The Cari surface shipped without it, because the backend exposes only `GET /api/v1/search` (ranked **post** results) and no username typeahead endpoint. The `mobile-search` spec records this as an explicit deferral tracked by issue #252, so finding a person still means guessing words from their posts. The username trigram index (`users_username_trgm_idx`, V13) already exists for exactly this lookup.

## What Changes

- **Backend: `GET /api/v1/search/usernames?q=<prefix>`.** Returns up to 5 users whose username starts with, or is trigram-similar to, the typed prefix: `{ "users": [{ "user_id", "username", "display_name", "is_premium" }] }`, snake_case like the search wire. Prefix matches rank first, then `similarity()`, then the username.
  - Reads `visible_users` only (shadow-banned and deleted users never appear), with the bidirectional `user_blocks` exclusion and the same effective-private gate search uses: a private profile appears only to its followers (`docs/02` § Search scope: "users NOT private").
  - Same gates and order as search: query guard → `search_enabled` kill switch (`503`) → Premium (`403 premium_required`) → rate limit (`429` + `Retry-After`) → query. The guard normalizes (NFKC, trim, one leading `@` dropped, lowercase) and accepts only a username-shaped `[a-z0-9_.]{2,60}` prefix; anything else is `400 invalid_query` with no Redis or DB call.
  - Own rate-limit bucket: 300 per rolling hour per user, `{scope:rate_search_suggest}:{user:<uuid>}`. Typing never spends the 60/hour search budget.
  - `SET LOCAL pg_trgm.similarity_threshold = 0.3`, like search. No migration: `users_username_trgm_idx` (GIN `gin_trgm_ops`) serves both the `LIKE` prefix and the `%` predicate.
- **Mobile: suggestion block on the Cari surface.** As the viewer types a username-shaped query, `SearchViewModel` fetches suggestions after a 300 ms pause (separate from the 500 ms post search), cancels a stale request on every keystroke, and renders up to 5 rows above the post results under a "Pengguna" label. Each row is the follow-list identity row (letter avatar, display name + Premium badge, `@username`), extracted to a shared `UserRow` component. A tap opens that user's profile (`ProfileRoute`).
  - Best-effort contract: no spinner of its own; an empty list, a `403`/`429`/`503`/`400`, a terminal `401`, a `5xx` or a transport failure all hide the block, and the post search is unaffected. The previous list stays until the next answer replaces it.
  - No suggestion request for a viewer known Free on entry (until a post search proves Premium), while the post search is rate limited, for a query that is not username-shaped, or below 2 characters. The block takes at most half of the screen below the search bar. The block is hidden while the surface is the Premium gate, the rate-limit panel, the disabled state or the session redirect.
- **Docs:** docs/03 § Search UX describes the shipped typeahead; docs/05 § Search Implementation adds the suggestion query; the docs/05 Layer-2 rate-limit table gains the 300/h row; docs/02 § Search notes the username suggestions.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `premium-search`: adds the username-suggestion endpoint, its query guard, gates, privacy rules, its own hourly rate limit, and the trigram threshold pin.
- `mobile-search`: the "Username autocomplete is explicitly deferred" requirement becomes the shipped typeahead (RENAMED + MODIFIED); the "SearchScreen renders the Cari surface" requirement gains the suggestion block and `onOpenProfile`, and the "Koin singletons behind a testable seam" requirement gains `suggestUsernames` (both MODIFIED); adds the suggestion data seam, debounce/cancel rules, the best-effort state contract, and the row tap → profile.

## Impact

- **Backend:** `core/data` `SearchRepository` (+ `UsernameSuggestion`), `infra/supabase` `JdbcSearchRepository`, `backend/ktor/.../search/` (`SearchService`, `SearchRateLimiter`, `SearchRoutes`), `Application.kt` wiring. New DB-backed tests.
- **Mobile:** `search/` (`SearchApiClient`, `SearchFlow`, `SearchRepository`, `SearchQueryGuard`), `screens/search/` (ViewModel, UiState, Screen), `ui/components/UserRow.kt` (extracted from `FollowListScreen`), `AppEntryProvider` (`onOpenProfile`). One new string (`search_suggestions_header`). Fakes and tests, incl. the iOS flow test.
- **Admin:** none (no moderation or ops dimension; the panel's own user lookup is unchanged).
- **Wire:** additive (a new route; no existing field changes).
- **Data:** no migration, no Flyway version.
- Closes #252.
