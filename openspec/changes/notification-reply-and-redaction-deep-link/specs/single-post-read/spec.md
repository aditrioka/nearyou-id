## ADDED Requirements

### Requirement: GET /api/v1/replies/{reply_id}/post resolves a visible reply to its parent post

The backend SHALL expose `GET /api/v1/replies/{reply_id}/post` (Bearer JWT via `AUTH_PROVIDER_USER`). It returns the parent post of a reply the caller can see, in the SAME `SinglePostResponse` projection, mixed-case wire, and field set as `GET /api/v1/posts/{post_id}`. It is used by notification deep-links whose target is a reply (`post_auto_hidden` with `target_type = "reply"`).

Resolution SHALL run in two steps.

**Step 1, the reply gate.** Resolve the reply's `post_id` through ONE SQL literal over `post_replies` that applies the canonical reply-list visibility predicates, keyed on the reply id:
- `deleted_at IS NULL`.
- Shadow-ban exclusion on the reply author via `LEFT JOIN visible_users` with the `(vu.id IS NOT NULL OR pr.author_id = :viewer)` own-reply bypass.
- `(is_auto_hidden = FALSE OR pr.author_id = :viewer)`: the auto-hide own-reply bypass.
- Bidirectional `user_blocks` NOT-IN on the reply author: both the `blocker_id =` and the `blocked_id =` subqueries in the same literal (`BlockExclusionJoinRule`).

**Step 2, the parent read.** Read the resolved `post_id` through the UNCHANGED single-post resolution (`PostReadService.getById`). The parent therefore inherits every single-post-read invariant: `visible_posts` with the bidirectional block NOT-IN on the post author, the own-content self arm, and NO coordinate or `display_location` projection.

Response mapping:
- An unknown reply, a reply hidden from the caller at step 1, and a parent unresolvable at step 2 SHALL all produce the SAME constant body `404 {"error":{"code":"post_not_found"}}`. It is emitted byte-identically via `respondText`, so a caller cannot tell which entity is hidden or which direction a block runs.
- A non-UUID `reply_id` SHALL produce `400 invalid_request`.
- A missing or invalid token SHALL produce `401`.

The endpoint is read-only, adds no schema, and SHALL NOT be rate-limited at the per-endpoint layer (parity with `GET /api/v1/posts/{post_id}`).

#### Scenario: A visible reply resolves to its parent post

- **GIVEN** viewer V, post P by author A (visible to V), and a live reply R on P by author B (visible to V)
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `200` with the `SinglePostResponse` for P (`id = P`, P's content and author display identity, the mixed-case `city_name`/`liked_by_viewer`/`reply_count` keys) AND no `latitude`/`longitude`/`display_location`/`actual_location` key is present

#### Scenario: The author of an auto-hidden reply resolves its parent

- **GIVEN** reply R on visible post P, where R has `is_auto_hidden = TRUE` and was authored by V
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `200` with P (the auto-hide own-reply bypass)

#### Scenario: Another viewer cannot resolve an auto-hidden reply

- **GIVEN** reply R by B with `is_auto_hidden = TRUE`
- **WHEN** viewer V (≠ B) calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `404` with body exactly `{"error":{"code":"post_not_found"}}`

#### Scenario: A soft-deleted reply is unresolvable

- **GIVEN** reply R with `deleted_at` set (including the caller's own)
- **WHEN** any viewer calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found`

#### Scenario: A shadow-banned reply author is hidden from others but not from themself

- **GIVEN** reply R by B, where B is shadow-banned, on a post visible to everyone
- **WHEN** viewer V (≠ B) calls `GET /api/v1/replies/{R}/post` AND B calls the same route
- **THEN** V receives the constant `404 post_not_found` AND B receives `200` with the parent post

#### Scenario: A block in either direction with the reply author hides the reply

- **GIVEN** reply R by B on a post visible to V, and a `user_blocks` row V→B (or B→V)
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found` for both directions (byte-identical bodies)

#### Scenario: An unresolvable parent collapses to the same 404

- **GIVEN** a visible reply R whose parent post P is soft-deleted, OR auto-hidden (V not P's author), OR authored by a shadow-banned user (V not that user), OR authored by a user in a block relationship with V in either direction
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found`, byte-identical to the unknown-reply case

#### Scenario: Unknown reply, malformed id, and unauthenticated calls

- **WHEN** V calls the route with a UUID matching no reply, OR a non-UUID `reply_id`, OR no Authorization header
- **THEN** the responses are respectively the constant `404 post_not_found`, `400` with `error.code = "invalid_request"`, and `401`
