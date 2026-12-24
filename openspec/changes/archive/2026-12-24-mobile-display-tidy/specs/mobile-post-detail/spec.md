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

### Requirement: Post header shows a follow toggle on another author's post

The post header SHALL render a follow toggle after the author identity (mockup frame 7 `.head` · `btn tonal sm`) when, and only when, the single-post freshness read has resolved all of:

- `isAuthor = false` (never on the viewer's own post);
- a non-null `authorUserId`;
- a non-null `followedByViewer` (`single-post-read`).

While the read is in flight, after it degrades to `Unavailable`, or against a backend that omits `followedByViewer`, the toggle SHALL be absent (the graceful absence of the Edit, Block and identity-tap affordances). A post whose author is blocked in either direction never resolves (the read answers the constant `404`), so it never shows the toggle.

The toggle SHALL have exactly two states, using the shipped profile copy: `stringResource(Res.string.profile_follow)` ("Ikuti", a `FilledTonalButton`) when the viewer does not follow the author, and `stringResource(Res.string.profile_unfollow)` ("Mengikuti", an `OutlinedButton`) when they do. There is no pending state: follows are immediate (`follow-system`) and a private profile gates reads only (`private-profile`). The button SHALL be the shared `ui/components/FollowToggle` that the follow-list rows use (34 dp tall at the normal text size and taller with larger text, 16 dp horizontal padding, bold label, the M3 48 dp minimum touch target), separated from the identity by 12 dp. The identity itself stays the profile tap target (§ "Post header identity row opens the author profile"); the toggle is a separate target.

Activating the toggle SHALL:

1. no-op while a previous toggle is in flight (the toggle renders disabled meanwhile);
2. flip the shown state optimistically and claim the in-flight slot synchronously, before any request;
3. call the shipped `ProfileFlow.follow(authorUserId)` (when not following) or `ProfileFlow.unfollow(authorUserId)` (when following) under `withContext(NonCancellable)`, so the write completes even if the screen is popped mid-request (docs/11 § 2.2);
4. settle through the shared `FollowToggleOutcome.settle(previouslyFollowed)` mapping: `Followed` / `Unfollowed` keep the confirmed value; `RateLimited` reverts and surfaces `ProfileMessage.FOLLOW_RATE_LIMITED`; `TargetGone` (the follow-POST constant `404`) reverts and surfaces `ProfileMessage.TARGET_UNAVAILABLE`; `NetworkError` reverts silently.

A surfaced message SHALL render in the screen's snackbar through the shared `ProfileMessage.resource()` mapping and SHALL be a nullable one-shot state field cleared by a callback (no event bus). The resume-time freshness read SHALL NOT overwrite the shown follow state while a toggle is in flight, nor with a value read before the most recent toggle; its other fields apply as before. The `authorUserId` remains a request argument only, never rendered or logged.

#### Scenario: Another author's post shows "Ikuti" once the freshness read resolves

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = false`
- **WHEN** the detail surface renders
- **THEN** the header shows a toggle labelled "Ikuti" beside the author identity

#### Scenario: A followed author shows "Mengikuti"

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = true`
- **WHEN** the detail surface renders
- **THEN** the header toggle is labelled "Mengikuti"

#### Scenario: The viewer's own post shows no follow toggle

- **GIVEN** a freshness read resolving `isAuthor = true`
- **WHEN** the detail surface renders
- **THEN** no node with text "Ikuti" or "Mengikuti" exists in the header AND no follow request is issued

#### Scenario: No toggle before or without a resolved freshness read

- **GIVEN** a freshness read that degraded to `Unavailable`, OR one that resolved `authorUserId` but no `followedByViewer`
- **WHEN** the detail surface renders
- **THEN** no follow toggle node exists

#### Scenario: Following is optimistic and settles

- **GIVEN** the toggle shows "Ikuti" for author "A"
- **WHEN** the toggle is tapped and `follow("A")` returns `Followed`
- **THEN** the toggle reads "Mengikuti" immediately (before the request completes) and stays "Mengikuti" AND exactly one `follow("A")` was issued

#### Scenario: Unfollowing is optimistic and settles

- **GIVEN** the toggle shows "Mengikuti" for author "A"
- **WHEN** the toggle is tapped and `unfollow("A")` returns `Unfollowed`
- **THEN** the toggle reads "Ikuti" AND exactly one `unfollow("A")` was issued

#### Scenario: A failed follow reverts

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `NetworkError`
- **THEN** the toggle reads "Ikuti" again AND no message is shown

#### Scenario: A rate-limited follow reverts with the rate-limit message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `RateLimited`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_follow_rate_limited)`

#### Scenario: A gone target reverts with the neutral unavailable message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `TargetGone`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_action_user_unavailable)`

#### Scenario: A second tap while in flight is ignored

- **GIVEN** a follow request in flight
- **WHEN** the toggle is activated again
- **THEN** no second follow / unfollow request is issued

#### Scenario: The follow write survives a pop

- **GIVEN** a follow request in flight
- **WHEN** the post-detail entry is popped (its `ViewModelStore` cleared) before the request returns
- **THEN** the follow request still runs to completion

#### Scenario: A resume read does not clobber a newer toggle

- **GIVEN** a freshness read that started while `followedByViewer = false`, then a tap that settled on `Followed`
- **WHEN** that read returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti" AND the read's content / `editedAt` are applied

#### Scenario: A read that started during the write does not undo the settled toggle

- **GIVEN** a follow tap whose request is in flight AND a freshness read that starts before the request settles
- **WHEN** the request settles on `Followed` AND the read then returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti"
