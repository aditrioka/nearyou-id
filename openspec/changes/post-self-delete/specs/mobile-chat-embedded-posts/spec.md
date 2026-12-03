## RENAMED Requirements

- FROM: `### Requirement: A hard-deleted source post renders a deleted-state card with no navigation`
- TO: `### Requirement: A deleted source post renders a deleted-state card with no navigation`

## MODIFIED Requirements

### Requirement: A deleted source post renders a deleted-state card with no navigation

A context card whose `embedded_post_snapshot` is present but whose `embedded_post_id` is null SHALL render the snapshot in the deleted state, labelled "Post ini sudah dihapus" (`chat_shared_post_deleted`, the canonical `docs/02` § Embedded Post Behavior copy), and SHALL NOT be tappable for navigation. The id is null in these cases:

- **Hard-deleted:** the source post was hard-deleted and the FK set the id to NULL.
- **Soft-deleted:** the source post was soft-deleted, for example by its author through `post-deletion`, and the message-list read projected the id as null (`chat-embedded-posts` § "Message list projects a soft-deleted source post as a null embedded_post_id").
- **Deleted on this device:** the id is in the session-deleted set (`mobile-post-deletion`). The thread projects such an embed with a null id, so a post the viewer deleted (for example from a post-detail opened from this card) renders deleted at once, without a resync.

The client SHALL NOT distinguish these cases; the card keys only off the null `embedded_post_id`.

**Merge.** The thread merges the REST, optimistic and realtime copies of a message by id. A copy whose snapshot is present and whose `embedded_post_id` is null SHALL win over a copy that still carries the id, the way redaction wins: a realtime copy (which carries the stored id) SHALL NOT revive a card that the REST read reported deleted.

#### Scenario: Deleted source post renders the deleted state
- **GIVEN** a context card with a non-null `embedded_post_snapshot` and a null `embedded_post_id`
- **WHEN** the thread renders it
- **THEN** the card shows the snapshot with the "Post ini sudah dihapus" label and tapping does not navigate

#### Scenario: A soft-deleted source post arrives as the same deleted state
- **GIVEN** the message-list response carries an embed message whose source post its author soft-deleted (so `embedded_post_id` is null, snapshot present)
- **WHEN** the thread renders it
- **THEN** the card renders the identical deleted state with no navigation AND no `single-post-read` freshness read is issued for it

#### Scenario: A realtime copy does not revive a deleted card
- **GIVEN** a message M arrived by realtime with `embedded_post_id` = P AND the REST resync then lists M with a null `embedded_post_id` and the same snapshot
- **WHEN** the thread merges the two copies
- **THEN** the merged M has a null `embedded_post_id` AND its card renders the deleted state

#### Scenario: A post deleted on this device renders deleted in an open thread
- **GIVEN** an open thread shows a live card for post P
- **WHEN** P is added to the session-deleted set
- **THEN** the card renders the deleted state with no navigation, without a REST resync

### Requirement: Context-card strings come from Compose Multiplatform Resources

Every user-facing string introduced by this capability — the "Bagikan ke chat" action, the "diedit sejak dibagikan" banner, the "Post ini sudah dihapus" deleted state, and the picker labels — SHALL be sourced from `Res.string.*` (the no-hardcoded-UI-strings invariant). No string literal SHALL be rendered directly in a composable.

#### Scenario: Embedded-post strings resolve from resources
- **WHEN** the embedded-post UI renders any of its labels
- **THEN** each label resolves from a `Res.string.*` key (no hardcoded literal in the composable)
