## ADDED Requirements

### Requirement: Profile list posts carry the editedAt edited indicator

Every `GlobalPostDto` element returned by `GET /api/v1/users/{user_id}/posts` (both the other-author path and the caller's own-content path) and by `GET /api/v1/user/liked-posts` SHALL carry the optional bare camelCase `editedAt` field with the same contract as the Global timeline: the post's most recent `post_edits.edited_at` (ISO-8601), omitted when the post has no `post_edits` rows, never derived from `posts.updated_at`. Each of the three list queries SHALL project it through the shared `POST_EDITED_AT_SQL` fragment keyed on the resolved row (`$POST_EDITED_AT_SQL AS edited_at`), so it adds no edit-existence signal for a post the list does not return. Access resolution, the constant 404, the `403 profile_private` gate, block exclusion, the own-content path, the keysets and the absence of coordinates SHALL be unchanged.

#### Scenario: An edited post in an author's list carries editedAt

- **GIVEN** author A's visible post has one `post_edits` row
- **WHEN** another viewer requests `GET /api/v1/users/{A}/posts`
- **THEN** that post's element carries `editedAt` equal to that row's `edited_at`

#### Scenario: The caller's own list and liked list carry editedAt for edited posts only

- **GIVEN** the caller has an edited own post and an unedited own post, and has liked another author's edited post
- **WHEN** the caller requests `GET /api/v1/users/{self}/posts` and `GET /api/v1/user/liked-posts`
- **THEN** the edited own post and the liked edited post carry `editedAt` AND the unedited own post has no `editedAt` key
