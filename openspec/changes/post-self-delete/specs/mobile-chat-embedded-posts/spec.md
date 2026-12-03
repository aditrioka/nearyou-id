## RENAMED Requirements

- FROM: `### Requirement: A hard-deleted source post renders a deleted-state card with no navigation`
- TO: `### Requirement: A deleted source post renders a deleted-state card with no navigation`

## MODIFIED Requirements

### Requirement: A deleted source post renders a deleted-state card with no navigation

A context card whose `embedded_post_snapshot` is present but whose `embedded_post_id` is null SHALL render the snapshot in a "post telah dihapus" state and SHALL NOT be tappable for navigation. The id is null in two cases:

- **Hard-deleted:** the source post was hard-deleted and the FK set the id to NULL.
- **Soft-deleted:** the source post was soft-deleted, for example by its author through `post-deletion`, and the message-list read projected the id as null (`chat-embedded-posts` § "Message list projects a soft-deleted source post as a null embedded_post_id").

The client SHALL NOT distinguish the two; it keys only off the null `embedded_post_id`.

#### Scenario: Deleted source post renders the deleted state
- **GIVEN** a context card with a non-null `embedded_post_snapshot` and a null `embedded_post_id`
- **WHEN** the thread renders it
- **THEN** the card shows the snapshot in a "post telah dihapus" state and tapping does not navigate

#### Scenario: A soft-deleted source post arrives as the same deleted state
- **GIVEN** the message-list response carries an embed message whose source post its author soft-deleted (so `embedded_post_id` is null, snapshot present)
- **WHEN** the thread renders it
- **THEN** the card renders the identical "post telah dihapus" state with no navigation AND no `single-post-read` freshness read is issued for it
