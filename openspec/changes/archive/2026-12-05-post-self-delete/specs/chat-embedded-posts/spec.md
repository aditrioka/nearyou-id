## ADDED Requirements

### Requirement: Message list projects a soft-deleted source post as a null embedded_post_id

`GET /api/v1/chat/{conversation_id}/messages` SHALL return `embedded_post_id: null` for an embed message whose source post is soft-deleted (`posts.deleted_at IS NOT NULL`). The `embedded_post_snapshot` and `embedded_post_edit_id` of that message SHALL be returned unchanged.

This is the soft-delete half of `docs/02` § Embedded Post Behavior: the snapshot still renders, with the deleted state. A null `embedded_post_id` is the existing wire meaning of "no live post to navigate to", which the hard-delete FK `ON DELETE SET NULL` already produces, so clients render both deletions the same way.

The projection SHALL test ONLY the source post's `deleted_at`. An auto-hidden post, a post by a shadow-banned author, or a post whose author the viewer blocked SHALL keep its non-null `embedded_post_id`, so the recipient never learns moderation or block state.

The stored `chat_messages.embedded_post_id` SHALL NOT be modified. The projection applies at read time only, and the send response and the Realtime broadcast are unchanged: a post must be live to be shared.

#### Scenario: Soft-deleted source post lists with a null id and the snapshot intact
- **GIVEN** S shared A's post P into a conversation with R AND A later soft-deleted P
- **WHEN** R lists the conversation's messages
- **THEN** that message carries `embedded_post_id: null` AND its `embedded_post_snapshot` equals the share-time snapshot AND the stored `chat_messages.embedded_post_id` still equals P

#### Scenario: A live source post keeps its id
- **GIVEN** S shared A's live post P
- **WHEN** R lists the conversation's messages
- **THEN** that message carries `embedded_post_id` = P

#### Scenario: Auto-hidden, shadow-banned-author and blocked-author source posts are not reported as deleted
- **GIVEN** S shared post P1, later auto-hidden (`is_auto_hidden = TRUE`, `deleted_at IS NULL`), post P2, whose author was later shadow-banned, AND post P3, whose author R later blocked
- **WHEN** R lists the conversation's messages
- **THEN** all three messages keep their non-null `embedded_post_id` (P1, P2 and P3)
