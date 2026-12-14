# post-deletion Specification

## Purpose

The backend author self-delete of a post. `DELETE /api/v1/posts/{post_id}` lets the authenticated author soft-delete their own post with one author-scoped `UPDATE posts SET deleted_at = NOW() WHERE id = ? AND author_id = ? AND deleted_at IS NULL`. It answers `204` for every well-formed id (own, someone else's, already deleted or nonexistent), so it is idempotent and reveals nothing, the same contract as the own-reply DELETE; a malformed id gets `400`, and banned or suspended callers get the auth-boundary `403`. It is not rate-limited and writes no audit row. A self-deleted post leaves every user-facing read and write path (single read, timelines, likes, replies, edit history, chat share) through the existing `deleted_at` filters, while the row, its edit history and its reports stay for moderation until the retention sweep.
## Requirements
### Requirement: Author self-delete endpoint soft-deletes the caller's own post

The backend SHALL expose `DELETE /api/v1/posts/{post_id}` under the authenticated user route group (`AUTH_PROVIDER_USER`).

- **Ordering:** auth, then path-UUID validation, then exactly one author-scoped soft-delete statement: `UPDATE posts SET deleted_at = NOW() WHERE id = :post_id AND author_id = :caller AND deleted_at IS NULL`.
- **Success:** answers `204 No Content` with an empty body.
- **Uniform 204 (anti-enumeration, the `post-replies` DELETE precedent):** the endpoint SHALL answer the same `204` whether the post was the caller's live post (now soft-deleted), another user's post, the caller's already-soft-deleted post, or a non-existent id. It SHALL NEVER answer `403` or `404` for these cases.
- **Row effects:** a post authored by someone else SHALL NOT be modified. An already-soft-deleted post SHALL keep its original `deleted_at`.
- **Non-UUID id:** a non-UUID `{post_id}` SHALL answer `400` with error code `invalid_request`, the code `GET`/`PATCH /api/v1/posts/{post_id}` use. This SHALL happen before any `posts` statement runs.
- **Auth:** an unauthenticated request SHALL answer `401`. A banned or suspended caller is rejected at the existing auth boundary with `403`, and no write runs.
- **Shadow ban:** the statement is author-scoped, so a shadow-banned author SHALL be able to delete their own post.

#### Scenario: Author deletes their own live post
- **GIVEN** user A authored live post P (`deleted_at IS NULL`)
- **WHEN** A sends `DELETE /api/v1/posts/{P}`
- **THEN** the response is `204` with an empty body AND `posts.deleted_at` for P is set (non-null) AND every other column of P is unchanged

#### Scenario: Deleting another user's post is a silent no-op
- **GIVEN** user B authored live post Q
- **WHEN** user A sends `DELETE /api/v1/posts/{Q}`
- **THEN** the response is `204` AND Q's `deleted_at` is still NULL

#### Scenario: Repeating the delete is idempotent and keeps the first timestamp
- **GIVEN** A's post P was soft-deleted at time T1
- **WHEN** A sends `DELETE /api/v1/posts/{P}` again
- **THEN** the response is `204` AND P's `deleted_at` still equals T1

#### Scenario: A non-existent post id answers 204
- **WHEN** A sends `DELETE /api/v1/posts/{random-uuid}`
- **THEN** the response is `204`

#### Scenario: A malformed post id answers 400 before any database work
- **WHEN** A sends `DELETE /api/v1/posts/not-a-uuid`
- **THEN** the response is `400` with error code `invalid_request` AND no `posts` row is modified

#### Scenario: Unauthenticated request is rejected
- **WHEN** a request without a valid access token sends `DELETE /api/v1/posts/{P}`
- **THEN** the response is `401` AND P is unchanged

#### Scenario: A shadow-banned author can delete their own post
- **GIVEN** A is shadow-banned and authored live post P
- **WHEN** A sends `DELETE /api/v1/posts/{P}`
- **THEN** the response is `204` AND P's `deleted_at` is set

### Requirement: Self-delete is not rate-limited and writes no audit row

`DELETE /api/v1/posts/{post_id}` SHALL NOT consume or check any rate-limit counter. It SHALL write no `admin_actions_log` row: self-delete is a user self-action, as own-reply delete is.

Deletion does not refund the creation-side counters: the Free daily post quota and the area-density cap are Redis creation counters, and the endpoint touches no Redis key.

#### Scenario: Many deletes in a row are never throttled
- **WHEN** A sends `DELETE /api/v1/posts/{id}` 30 times in a row for distinct ids
- **THEN** every response is `204` AND none is `429`

#### Scenario: No audit row is written
- **WHEN** A deletes their own post P
- **THEN** no `admin_actions_log` row references P

### Requirement: A self-deleted post is gone from every user-facing read and write path

Once its author has soft-deleted it, a post SHALL behave like every other soft-deleted post on all user-facing paths, the author's own included. The existing paths already enforce `deleted_at IS NULL` through `visible_posts` or explicit predicates; this requirement pins the outcome for the self-delete writer.

- **Single-post read:** `GET /api/v1/posts/{post_id}` SHALL answer the constant `404 post_not_found`.
- **Timelines:** the post SHALL be absent from the Nearby and Global timelines for every viewer, the author included. The own-content self-arm keeps `deleted_at IS NULL`.
- **Likes and replies:** `POST /api/v1/posts/{post_id}/like`, `POST /api/v1/posts/{post_id}/replies`, `GET /api/v1/posts/{post_id}/replies` and `GET /api/v1/posts/{post_id}/likes/count` SHALL answer `404 post_not_found`.
- **Edit history:** `GET /api/v1/posts/{post_id}/edits`, which returns every prior content version, SHALL answer `404 post_not_found` (`post-editing`).
- **Reports:** reporting the post SHALL answer `404 target_not_found` (`reports`).
- **Editing:** `PATCH /api/v1/posts/{post_id}` SHALL answer `404` (`post-editing`).
- **Chat embed:** sharing the post into chat SHALL answer the constant `404` (`chat-embedded-posts`).
- **Search:** search SHALL NOT return the post (`premium-search`).

#### Scenario: Deleted post is unreadable, untimelined, and unengageable for its author
- **GIVEN** A deleted their own post P via `DELETE /api/v1/posts/{P}`
- **WHEN** A requests `GET /api/v1/posts/{P}`, the Global timeline, the Nearby timeline centred on P, `POST /api/v1/posts/{P}/like`, `POST /api/v1/posts/{P}/replies`, `GET /api/v1/posts/{P}/replies`, `GET /api/v1/posts/{P}/likes/count` and P's edit history
- **THEN** the single-post read answers `404 post_not_found` AND neither timeline contains P AND the like, reply, replies-list and like-count calls answer `404 post_not_found` AND the edit history resolves no post (the route's `404 post_not_found`)

#### Scenario: Deleted post is gone for other viewers too
- **GIVEN** A deleted their own post P
- **WHEN** another user B requests the Global timeline and `GET /api/v1/posts/{P}`
- **THEN** the timeline does not contain P AND the single-post read answers `404 post_not_found`

### Requirement: Moderation evidence survives a self-delete

A self-delete SHALL only set `deleted_at`. The row, its `post_edits` history, its `reports` and its `moderation_queue` rows SHALL be retained, so admin moderation keeps working on a reported post its author later deleted:

- The admin report queue SHALL still list the report.
- The report's action user SHALL still resolve to the post author (the queue reads raw `posts`).
- A CSAM takedown of an image the author's already-deleted post carries still resolves that post as the affected post (`csam-detection` § "`POST /internal/csam-webhook` executes the fixed-policy takedown", step 2), as long as the post has not yet been purged.

The row is hard-deleted only by the `scheduled-retention-cleanup` soft-deleted post purge, 30 days after `deleted_at` (`docs/06` § Retention Policy). The purge holds the post while it, or one of its replies, has a `pending` report or a `pending` moderation-queue row other than `csam_detected`, so evidence under review survives past 30 days. Once purged, the post's `reports` and `moderation_queue` rows are kept under their own retention windows, with a dangling `target_id`.

#### Scenario: A reported post deleted by its author stays actionable in the admin queue
- **GIVEN** user B reported A's post P AND A then deleted P via `DELETE /api/v1/posts/{P}`
- **WHEN** an admin lists the report queue
- **THEN** the report on P is listed AND its resolved action user is A

#### Scenario: A pending report keeps a self-deleted post past the 30-day purge
- **GIVEN** user B reported A's post P AND A deleted P more than 30 days ago AND B's report is still `pending`
- **WHEN** the retention worker runs
- **THEN** P still exists AND the report queue still resolves its action user to A

