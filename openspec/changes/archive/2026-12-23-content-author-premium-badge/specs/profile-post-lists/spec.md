## ADDED Requirements

### Requirement: Profile list posts carry the author Premium flag

Every element returned by `GET /api/v1/users/{user_id}/posts` (the other-author path and the caller's own-content path) and by `GET /api/v1/user/liked-posts` SHALL carry the bare camelCase boolean `authorIsPremium`, always present, with the same contract as the Global timeline (`content-author-premium` § "One rule decides the author Premium flag"). Access resolution, the constant 404, the `403 profile_private` gate, block exclusion, the own-content path, the keysets and the absence of coordinates SHALL be unchanged.

#### Scenario: Another user's list carries their flag

- **GIVEN** a `premium_active` author and a `free` author, each with a visible post
- **WHEN** a viewer requests `GET /api/v1/users/{user_id}/posts` for each
- **THEN** every element of the first list has `authorIsPremium = true` AND every element of the second has `false`

#### Scenario: The own list and the liked list carry it too

- **GIVEN** a `premium_active` caller with an own post, who has liked their own post, a `free` author's post and a `premium_billing_retry` author's post
- **WHEN** the caller requests their own posts and `GET /api/v1/user/liked-posts`
- **THEN** the caller's own post has `authorIsPremium = true` in both lists AND the two liked posts by others have `false`

#### Scenario: A liked post by a deleted Premium author has no flag

- **GIVEN** the caller liked a post whose author was deleted while `premium_active`
- **WHEN** the caller requests `GET /api/v1/user/liked-posts`
- **THEN** that element's `authorIsPremium` is `false`
