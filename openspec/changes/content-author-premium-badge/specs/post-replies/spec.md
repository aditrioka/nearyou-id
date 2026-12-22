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
