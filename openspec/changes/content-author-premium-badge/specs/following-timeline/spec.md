## ADDED Requirements

### Requirement: Following posts carry the author Premium flag

Every post element in the `GET /api/v1/timeline/following` response (`FollowingPostDto`) SHALL carry a bare camelCase boolean `authorIsPremium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical query SHALL project it as `author_is_premium` from the author's `users` row it already joins. Everything else in the query SHALL stay the same: the `visible_posts` source, the bidirectional `user_blocks` exclusion, the follows filter (and the deliberate absence of a self arm), the keyset and the page cap.

#### Scenario: The flag follows the author's subscription

- **GIVEN** posts visible to the viewer on the Following feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three AND no element has a snake_case `author_is_premium` key

#### Scenario: A deleted Premium author's post has no flag

- **GIVEN** a post by a deleted author whose row still says `premium_active` is visible on the Following feed as "Akun Dihapus"
- **WHEN** the viewer requests `GET /api/v1/timeline/following`
- **THEN** that element's `authorIsPremium` is `false`
