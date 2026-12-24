## MODIFIED Requirements

### Requirement: Replies list mirrors the shipped snake_case wire with loading, empty, and error states

`ReplyApiClient` SHALL issue `GET /api/v1/posts/{post_id}/replies` and parse `@Serializable` DTOs whose wire names match the SHIPPED backend serialization in `backend/ktor/.../engagement/ReplyRoutes.kt` (`ReplyDto` / `ReplyListResponse`). The wire is **snake_case**, NOT the timelines' camelCase.

`ReplyDto` fields:
- `id` (bare String);
- `@SerialName("post_id") postId`;
- `@SerialName("author_id") authorId`;
- `@SerialName("author_username") authorUsername: String? = null` + `@SerialName("author_display_name") authorDisplayName: String? = null` — the author **display identity**, added by `mobile-block-from-content` design D7; nullable-with-default so a body from an older backend still decodes;
- `@SerialName("author_is_premium") authorIsPremium: Boolean = false` — whether the author shows the Premium badge; the default covers a body from an older backend;
- `content` (bare);
- `@SerialName("is_auto_hidden") isAutoHidden` (Boolean);
- `@SerialName("created_at") createdAt`;
- `@SerialName("updated_at") updatedAt: String?`;
- `@SerialName("deleted_at") deletedAt: String?`.

`ReplyListResponse` fields:
- `replies: List<ReplyDto>` (bare);
- `@SerialName("next_cursor") nextCursor: String? = null`.

The `next_cursor` key is snake_case and MUST differ from the timelines' camelCase `nextCursor`.

As of `post-detail-vm-reply-delete-restyle` (mockup frame 7 · "Detail postingan + balasan"), the replies SHALL be introduced by a subhead `stringResource(Res.string.post_detail_replies_header)` formatted with the displayed reply count ("N balasan"). Each reply SHALL render as a **full-bleed list item**, not a card:

- A leading shared `LetterAvatar` (rendered only with a wire identity).
- A text column holding:
  - a first line with the `authorDisplayName` (bold; the `@handle` fallback when the display name is blank), the Premium badge when `authorIsPremium` (§ "Reply rows show the Premium badge next to a Premium author's name"), then the separator and the `created_at` treatment;
  - the reply `content` below it.
- The trailing overflow kebab.

When the identity fields are null/blank (an older-backend body), the avatar and name SHALL be omitted gracefully (no empty row, no crash — the post header's legacy-payload precedent), and the date + content still render. The reply `author_id` (a UUID) stays NEVER rendered.

States:
- a loading state (`stringResource(Res.string.loading)`);
- an empty state (`stringResource(Res.string.post_detail_replies_empty)`);
- the reply list;
- an error state (`stringResource(Res.string.signin_error_network)` + a `stringResource(Res.string.cta_retry)` control).

`next_cursor` SHALL be parsed + retained AND SHALL drive replies cursor load-more per the § "Replies list wires cursor load-more via PostDetailViewModel" requirement.

A returned reply MAY carry `is_auto_hidden = true` ONLY when it is the viewer's OWN reply. The backend's author-bypass `is_auto_hidden = FALSE OR author_id = :viewer` lives in the `PostReplyRepository.listByPost` query (impl in `core/data/.../repository/PostReplyRepository.kt`, surfaced via `engagement/ReplyService.list`), so no other reply with the flag set is ever returned. In v1 the `is_auto_hidden` flag SHALL be **parsed but NOT surfaced**: the viewer's own auto-hidden reply renders identically to a live reply, matching the backend's author-bypass intent. No "under review" badge or dimming is added in this change.

Similarly `deleted_at` is faithfully parsed (the DTO mirrors the wire) but is effectively dead on this list path, because the backend excludes `deleted_at IS NOT NULL` rows.

#### Scenario: Replies parse against the shipped snake_case wire

- **GIVEN** a `MockEngine` returning `200` with `{ "replies": [ { "id": "...", "post_id": "...", "author_id": "...", "author_username": "sinta.mhr", "author_display_name": "Sinta Maharani", "content": "hi", "is_auto_hidden": false, "created_at": "2026-06-06T00:00:00Z", "updated_at": null, "deleted_at": null } ], "next_cursor": "tok" }`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the reply exposes `content = "hi"`, `authorUsername = "sinta.mhr"`, `authorDisplayName = "Sinta Maharani"` AND `nextCursor = "tok"`

#### Scenario: A body without the identity fields still decodes — older-backend guard

- **GIVEN** a `MockEngine` returning a reply object WITHOUT `author_username` / `author_display_name` keys (an older backend)
- **WHEN** the response is parsed
- **THEN** parsing succeeds with null identity fields AND the reply row renders content + timestamp with NO avatar or name (graceful omission, no crash)

#### Scenario: camelCase next_cursor does NOT populate — negative guard against the timeline assumption

- **GIVEN** a `MockEngine` returning `{ "replies": [], "nextCursor": "tok" }` (the timelines' camelCase key, NOT the shipped reply wire)
- **THEN** `ReplyListResponse.nextCursor` is `null` (the camelCase key does not bind under the `@SerialName("next_cursor")` mapping) — a fixture MUST assert this so the casing regression cannot slip in

#### Scenario: Empty replies show the empty-state copy

- **WHEN** the replies outcome is `Loaded` with an empty list
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_replies_empty)`

#### Scenario: The replies subhead shows the live count

- **GIVEN** a route payload with `replyCount = 4`
- **WHEN** the detail surface renders
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_replies_header)` formatted with `4`

#### Scenario: Reply row renders the display identity but never the author UUID

- **GIVEN** a reply with `author_id = "11111111-1111-1111-1111-111111111111"`, `author_username = "sinta.mhr"`, `author_display_name = "Sinta Maharani"`
- **WHEN** the reply row renders
- **THEN** the rendered tree contains a node whose text is `"Sinta Maharani"` (the identity line, mockup frame 7) AND NO node whose text contains `"11111111-1111-1111-1111-111111111111"`

#### Scenario: Viewer's own auto-hidden reply is parsed but rendered normally (v1)

- **GIVEN** a reply returned with `is_auto_hidden = true` (the only reachable case: it is the viewer's own reply, per the backend author-bypass)
- **WHEN** the reply row renders
- **THEN** parsing succeeds AND the row renders identically to a live reply (no "under review" badge, no dimming) — the flag is parsed but not surfaced in v1
