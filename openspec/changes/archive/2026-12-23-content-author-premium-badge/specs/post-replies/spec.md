## ADDED Requirements

### Requirement: Replies carry the author Premium flag

Every reply in the `GET /api/v1/posts/{post_id}/replies` response, and the `201` body of `POST /api/v1/posts/{post_id}/replies`, SHALL carry the snake_case boolean `author_is_premium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The list query SHALL project it from the raw `users` row (`au`) that already supplies the author's name and handle, never from the `visible_users` row (`vu`), which a shadow-banned caller does not have. The `201` body SHALL carry the caller's own flag, read in the same insert statement that returns their name, so the client's optimistic row matches the row a later list read returns. No visibility predicate, ordering or limit changes, and every other field is unchanged.

#### Scenario: The list carries each reply author's flag

- **GIVEN** a post with visible replies by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** a viewer requests the replies
- **THEN** `author_is_premium` is `true` on the first reply and `false` on the other three AND no reply has a camelCase `authorIsPremium` key

#### Scenario: The 201 body carries the caller's own flag

- **WHEN** a `premium_active` caller and a `free` caller each post a reply
- **THEN** the first `201` body has `author_is_premium = true` AND the second has `author_is_premium = false`

#### Scenario: A shadow-banned Premium caller's own replies keep the flag

- **GIVEN** a shadow-banned `premium_active` caller
- **WHEN** they post a reply and then read the replies
- **THEN** `author_is_premium` is `true` in the `201` body and on their reply in the list

## MODIFIED Requirements

### Requirement: POST replies — INSERT and success response

On successful visibility resolution, the service SHALL `INSERT INTO post_replies (post_id, author_id, content) VALUES (:post_id, :caller, :content)` and return the inserted row. The endpoint MUST respond HTTP 201 with body:

```json
{
  "id": "<uuid>",
  "post_id": "<uuid>",
  "author_id": "<uuid>",
  "author_username": "<string>",
  "author_display_name": "<string>",
  "author_is_premium": <boolean>,
  "content": "<string>",
  "is_auto_hidden": false,
  "created_at": "<ISO-8601 UTC>",
  "updated_at": null,
  "deleted_at": null
}
```

`is_auto_hidden` MUST be `false` on a fresh INSERT (column default). `updated_at` and `deleted_at` MUST be `null` on a fresh INSERT. `author_id` MUST be the caller's UUID (derived from the JWT `sub`, not the request body).

As of `mobile-block-from-content` (design D7), the 201 body SHALL additionally carry `author_username` + `author_display_name` — the **caller's own** display identity (projected from `users` on the INSERT-RETURNING path; a raw-`users` read of self, so a shadow-banned caller still gets their own identity) — so the client's optimistic local prepend renders the same identity row as a list-fetched reply. `author_is_premium` (§ "Replies carry the author Premium flag") comes from that same row, for the same reason.

#### Scenario: Happy path returns 201 with full reply
- **WHEN** a visible post exists AND the caller sends `{ "content": "nice post" }`
- **THEN** the response is HTTP 201 AND the body contains `id`, `post_id`, `author_id = caller`, `author_username` + `author_display_name` equal to the caller's own username + display name, `content = "nice post"`, `is_auto_hidden = false`, `created_at` non-null, `updated_at = null`, `deleted_at = null`

#### Scenario: author_id comes from JWT, not body
- **WHEN** the body includes `{ "content": "hi", "author_id": "<different uuid>" }` (rogue client trying to spoof)
- **THEN** the INSERT uses the JWT `sub` UUID and ignores the body's `author_id`

### Requirement: GET replies — response shape

A successful response SHALL be HTTP 200 with body:

```json
{
  "replies": [
    {
      "id": "<uuid>",
      "post_id": "<uuid>",
      "author_id": "<uuid>",
      "author_username": "<string>",
      "author_display_name": "<string>",
      "author_is_premium": <boolean>,
      "content": "<string>",
      "is_auto_hidden": <boolean>,
      "created_at": "<ISO-8601 UTC>",
      "updated_at": "<ISO-8601 UTC or null>",
      "deleted_at": null
    }
  ],
  "next_cursor": "<string or null>"
}
```

`deleted_at` MUST always be `null` in the response (soft-deleted rows are excluded upstream by the query). `is_auto_hidden` MUST reflect the stored column value verbatim — the author's response MAY contain rows with `is_auto_hidden = true`; other viewers will never see such rows (filtered by the query).

As of `mobile-block-from-content` (design D7), each reply SHALL additionally carry `author_username` + `author_display_name` — the reply author's public **display identity** (the same values every post card already renders for post authors), added so the client can render the mockup-frame-7 reply identity row and the canonical "Blokir @{username}" copy. Both are non-null strings sourced from the canonical-query identity projection. Every pre-existing field is unchanged (additive-only). `author_is_premium` is a boolean that is always present (§ "Replies carry the author Premium flag").

#### Scenario: deleted_at always null in response
- **WHEN** any reply appears in the response
- **THEN** its `deleted_at` field is JSON `null`

#### Scenario: Author sees is_auto_hidden = true
- **WHEN** reply R has `is_auto_hidden = TRUE` AND the caller is R's author
- **THEN** R appears in the response with `is_auto_hidden = true`

#### Scenario: Replies carry the author display identity
- **GIVEN** a visible reply authored by user X with `username = "raka.jkt"`, `display_name = "Raka Pratama"`
- **WHEN** the reply appears in a GET replies response
- **THEN** it carries `author_username = "raka.jkt"` AND `author_display_name = "Raka Pratama"` AND every pre-existing field (`id`, `post_id`, `author_id`, `content`, `is_auto_hidden`, `created_at`, `updated_at`, `deleted_at`) is present and unchanged
