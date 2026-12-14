-- V46: indexes for the soft-deleted post purge and the post-edit-history purge
-- (scheduled-retention-cleanup, #548).
--
-- 1. posts_deleted_at_idx — the purge predicate. The /internal/cleanup worker hard-deletes posts
--    soft-deleted more than 30 days ago (`deleted_at < NOW() - INTERVAL '30 days'`, docs/06
--    § Retention Policy). No existing index leads with deleted_at (posts_author_idx is partial on
--    `deleted_at IS NULL`, the opposite set), so without this the daily sweep would scan the whole
--    posts heap: the widest table, with two geography columns, a tsvector and a trigram GIN.
--    Partial on `deleted_at IS NOT NULL`: it holds only soft-deleted rows, and the sweep's strict
--    `<` implies the predicate, so the planner can use it.
--
-- 2-4. The FK cascades the purges fire, one lookup per deleted row:
--    - post_replies.post_id (ON DELETE CASCADE): post_replies_post_idx is partial on
--      `deleted_at IS NULL`, so it cannot find a purged post's soft-deleted replies, and the
--      cascade would scan post_replies once per purged post. Full index.
--    - chat_messages.embedded_post_id / embedded_post_edit_id (ON DELETE SET NULL): no index, so
--      every purged post or edit would scan chat_messages. Partial on IS NOT NULL, like V38's
--      chat_messages_embedded_post_author_idx: embeds are a small slice of chat rows, and the
--      FK's `= $1` lookup implies the predicate.
--    post_likes (PK leads with post_id) and post_edits (post_edits_post_id_idx) are covered.
--
-- No NOW() in any WHERE clause (partial-index invariant, openspec/project.md § Coding Conventions).
-- Plain CREATE INDEX: Flyway runs each migration in a transaction, which rules out CONCURRENTLY.
-- Production is not live yet, and staging's tables are tiny.
CREATE INDEX posts_deleted_at_idx ON posts (deleted_at) WHERE deleted_at IS NOT NULL;

CREATE INDEX post_replies_post_id_idx ON post_replies (post_id);

CREATE INDEX chat_messages_embedded_post_idx
    ON chat_messages (embedded_post_id)
    WHERE embedded_post_id IS NOT NULL;

CREATE INDEX chat_messages_embedded_post_edit_idx
    ON chat_messages (embedded_post_edit_id)
    WHERE embedded_post_edit_id IS NOT NULL;
