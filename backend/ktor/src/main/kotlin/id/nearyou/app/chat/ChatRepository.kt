package id.nearyou.app.chat

import id.nearyou.app.core.domain.lint.AllowContentWriteWithoutModeration
import id.nearyou.app.core.domain.lint.AllowMissingBlockJoin
import id.nearyou.app.core.domain.lint.AllowRawPostsRead
import id.nearyou.app.infra.db.UserPairLock
import id.nearyou.app.user.personCitySql
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** The `unread_count` ceiling: a value of [UNREAD_COUNT_CAP] means "this many or more" (the client shows 99+). */
const val UNREAD_COUNT_CAP: Int = 100

/** Characters of a message's text a conversation row carries (docs/03: the push preview limit). */
const val LAST_MESSAGE_PREVIEW_MAX: Int = 100

/**
 * The conversation-list projection shared by [ChatRepository.listMyConversations] and
 * [ChatRepository.findMyConversation]: the caller's active participation (`me`), the other active
 * participant (`other`), and the partner identity via `LEFT JOIN visible_users` with COALESCE
 * placeholders (shadow-banned / filtered partner → 'akun_dihapus'). Binds `?` = viewer twice.
 * No `user_blocks` filter on the ROWS: chat history stays readable after a block (docs/02-Product.md:234). The lint
 * allowlist marker is function-scoped, so each function that returns these rows carries its own
 * `@allow-no-block-exclusion` comment; none is needed (or effective) on this top-level value. The rule reads literal
 * text only and cannot see through an interpolated `$CONVERSATION_LIST_SELECT`. [ChatRepository.countUnreadConversations]
 * carries none: it counts only rows with unread messages, which the block pair below zeroes.
 *
 * `unread_count` (chat-unread-badge, design D1): the partner's unredacted messages after the caller's
 * `last_read_at` (all of them while it is NULL), capped at 100. A block in either direction, or a shadow-banned
 * partner (the same raw-`users` predicate [ChatRepository.listMessages] uses to hide that sender), counts 0, so the
 * badge never exceeds what the thread shows. Served by `chat_messages_conv_idx (conversation_id, created_at DESC)`:
 * the partner is matched as `sender_id <> me` (a 1:1 conversation has one other sender), which no index can serve, so
 * the planner cannot pick `chat_messages_sender_idx` and walk the partner's sends in every other conversation. The
 * walk is then bounded by this conversation's messages since `last_read_at`.
 *
 * Lint note: the unread CASE reads `users` and `chat_messages`, and the query passes `BlockExclusionJoinRule` only
 * because that CASE carries the bidirectional `user_blocks` pair. Any further protected-table read added here needs
 * its own block AND shadow-ban predicate: the rule will not flag its absence. The last-message preview is read
 * outside this literal, by [withLastMessage].
 *
 * `internal`: ChatUnreadRouteTest plans it to pin the unread subquery's index condition.
 */
internal val CONVERSATION_LIST_SELECT: String =
    """
    SELECT c.id AS conv_id,
           c.created_at AS conv_created_at,
           c.created_by AS conv_created_by,
           c.last_message_at AS conv_last_message_at,
           me.user_id AS viewer_id,
           other.user_id AS partner_id,
           COALESCE(u.username, 'akun_dihapus') AS partner_username,
           COALESCE(u.display_name, 'Akun Dihapus') AS partner_display_name,
           COALESCE(u.subscription_status = 'premium_active', FALSE) AS partner_is_premium,
           CASE
             WHEN EXISTS (SELECT 1 FROM users su
                           WHERE su.id = other.user_id AND su.is_shadow_banned = TRUE)
               OR EXISTS (SELECT 1 FROM user_blocks ub
                           WHERE (ub.blocker_id = me.user_id AND ub.blocked_id = other.user_id)
                              OR (ub.blocker_id = other.user_id AND ub.blocked_id = me.user_id))
             THEN 0
             ELSE (SELECT COUNT(*) FROM (
                     SELECT 1 FROM chat_messages cm
                      WHERE cm.conversation_id = c.id
                        AND cm.sender_id <> me.user_id
                        AND cm.redacted_at IS NULL
                        AND cm.created_at > COALESCE(me.last_read_at, '-infinity'::timestamptz)
                      LIMIT $UNREAD_COUNT_CAP) unread)
           END AS unread_count
      FROM conversations c
      JOIN conversation_participants me
        ON me.conversation_id = c.id
       AND me.user_id = ?
       AND me.left_at IS NULL
      JOIN conversation_participants other
        ON other.conversation_id = c.id
       AND other.user_id <> ?
       AND other.left_at IS NULL
      LEFT JOIN visible_users u ON u.id = other.user_id
    """.trimIndent()

/**
 * Adds each row's newest message the viewer may see (chat-list-preview-search, design D1) to [pageSql], a
 * [CONVERSATION_LIST_SELECT] that already carries its WHERE / ORDER BY / LIMIT. The lateral read runs per RETURNED row,
 * one `chat_messages_conv_idx` probe each; inside [pageSql] it would probe every conversation the viewer has.
 *
 * The sender filter and the order are the ones of [ChatRepository.listMessages], so the preview is always the message at
 * the bottom of the opened thread. Keep the two in step. A block does not hide it (history stays readable). Redacted
 * text is dropped here, so it never leaves the database.
 */
private fun withLastMessage(pageSql: String): String {
    // @allow-no-block-exclusion: chat-history-readable-after-block
    return """
        SELECT page.*,
               lm.content AS lm_content,
               lm.created_at AS lm_created_at,
               lm.is_own AS lm_is_own,
               lm.is_redacted AS lm_is_redacted
          FROM (
        $pageSql
               ) page
          LEFT JOIN LATERAL (
                SELECT CASE WHEN cm.redacted_at IS NULL THEN LEFT(cm.content, $LAST_MESSAGE_PREVIEW_MAX) END AS content,
                       cm.created_at,
                       cm.sender_id = page.viewer_id AS is_own,
                       cm.redacted_at IS NOT NULL AS is_redacted
                  FROM chat_messages cm
                 WHERE cm.conversation_id = page.conv_id
                   AND (
                        cm.sender_id = page.viewer_id
                     OR NOT EXISTS (
                            SELECT 1 FROM users su
                             WHERE su.id = cm.sender_id
                               AND su.is_shadow_banned = TRUE
                        )
                   )
                 ORDER BY cm.created_at DESC, cm.id DESC
                 LIMIT 1
               ) lm ON TRUE
         ORDER BY page.conv_last_message_at DESC NULLS LAST, page.conv_created_at DESC, page.conv_id DESC
        """
}

/**
 * Chat data-plane repository per `chat-foundation` design.
 *
 * **Lock layering (design.md § D1)**: [findOrCreate1to1] takes a per-user-pair advisory lock
 * (`hashtext(LEAST||':'||GREATEST)`) for the duration of the create-or-return transaction,
 * then a per-conversation advisory lock (`hashtext(:conversation_id)`) before the participant
 * INSERTs. Both `pg_advisory_xact_lock(...)` so they release on commit/rollback.
 *
 * **Block contract (design.md § D5 + D10)**: send + create enforce 403 via explicit
 * bidirectional `user_blocks` queries. List-conversations and list-messages do NOT exclude
 * conversations / messages by `user_blocks` — per `docs/02-Product.md:234`, "Existing
 * conversations remain visible in history" applies to BOTH list views. The query sites carry
 * the source-comment annotation `// @allow-no-block-exclusion: chat-history-readable-after-block`
 * so `BlockExclusionJoinRule` is suppressed (per design.md § D10 — the rule already recognizes
 * the marker; see lint/detekt-rules/src/main/kotlin/.../BlockExclusionJoinRule.kt).
 *
 * **Shadow-ban (design.md § D9)**: list-messages inlines the per-row carve-out filter
 * `(sender_id = :viewer OR NOT EXISTS shadow-ban-on-sender)` so a shadow-banned user always
 * sees their own messages while non-banned viewers never see a shadow-banned sender's. The
 * recipient-existence check in [findOrCreate1to1] reads RAW `users` (NOT `visible_users`) so
 * a 201/404 differential cannot leak shadow-ban state to a probing third party.
 *
 * **Redaction render (design.md § D6)**: when `redacted_at IS NOT NULL`, the API NULL-masks
 * `content` and OMITS `redaction_reason` from the body. Both transformations happen at the
 * route handler via [chatMessageJson] — the repository returns the raw row.
 */
class BlockedException : RuntimeException("blocked")

class SelfDmException : RuntimeException("self_dm")

class RecipientNotFoundException : RuntimeException("recipient_not_found")

class NotParticipantException : RuntimeException("not_participant")

class ConversationNotFoundException : RuntimeException("conversation_not_found")

/**
 * The `embedded_post_id` on a send did not resolve to a post the sender can see (unknown /
 * soft-deleted / blocked-either-direction / shadow-banned-author-and-sender-is-not-author /
 * auto-hidden). The route maps this to the project constant-404 so a forbidden post is
 * indistinguishable from a non-existent one (`chat-embedded-posts` visibility requirement).
 */
class EmbeddedPostNotFoundException : RuntimeException("embedded_post_not_found")

data class ConversationRow(
    val id: UUID,
    val createdAt: Instant,
    val createdBy: UUID,
    val lastMessageAt: Instant?,
)

data class ParticipantRow(
    val conversationId: UUID,
    val userId: UUID,
    val slot: Int,
    val joinedAt: Instant,
    val leftAt: Instant?,
)

data class CreateConversationOutcome(
    val conversation: ConversationRow,
    val participants: List<ParticipantRow>,
    val wasCreated: Boolean,
)

data class ConversationListRow(
    val conversation: ConversationRow,
    val partnerId: UUID,
    val partnerUsername: String,
    val partnerDisplayName: String,
    val partnerIsPremium: Boolean,
    /** The caller's unread count for this conversation (design D1), capped at [UNREAD_COUNT_CAP]. */
    val unreadCount: Int,
    /** The newest message the caller may see in this conversation; null when there is none. */
    val lastMessage: LastMessagePreview?,
    /** The partner's city, on the by-id read only ([personCitySql]); null on the list. */
    val partnerLocationCity: String? = null,
)

/**
 * A conversation row's last-message preview. [content] is cut to [LAST_MESSAGE_PREVIEW_MAX] characters and null for a
 * redacted message or a shared post without text (the table forbids a message with neither text nor post).
 */
data class LastMessagePreview(
    val content: String?,
    val createdAt: Instant,
    val isOwn: Boolean,
    val isRedacted: Boolean,
)

data class ChatMessageRow(
    val id: UUID,
    val conversationId: UUID,
    val senderId: UUID,
    val content: String?,
    val createdAt: Instant,
    val redactedAt: Instant?,
    // chat-embedded-posts: populated only for an embed message (NULL for a plain text /
    // redacted message). `embeddedPostId` is the source post UUID, or NULL once the source post
    // is deleted: hard (the ON DELETE SET NULL FK) or soft (the list-read projection, which never
    // rewrites the stored column); `embeddedPostSnapshot` is the
    // self-contained coordinate-free snapshot JSONB; `embeddedPostEditId` is the
    // version-at-share-time anchor (latest `post_edits.id`, NULL when the post was unedited).
    val embeddedPostId: UUID? = null,
    val embeddedPostSnapshot: JsonElement? = null,
    val embeddedPostEditId: UUID? = null,
)

/** A successful mark-read. [readThroughToPublish] is the `read_receipt` value, or null when nothing should be sent. */
data class MarkReadResult(
    val readThroughToPublish: Instant?,
)

/** One message-list read: the rows plus the partner's read-through (`chat-read-receipts`, null when hidden). */
data class MessagePage(
    val rows: List<ChatMessageRow>,
    val partnerReadThrough: Instant?,
)

/**
 * Server-built embed payload for a share-a-post-to-chat send (`chat-embedded-posts`). The
 * service resolves the post for the sender (visibility-respecting) and serializes
 * [snapshotJson] (the coordinate-free `embedded_post_snapshot`) before persistence; the
 * repository writes the three columns in the same INSERT as the chat row.
 */
data class EmbeddedPostData(
    val postId: UUID,
    /** Raw JSON text of the snapshot, cast to `jsonb` in the INSERT. */
    val snapshotJson: String,
    /** Version-at-share-time anchor: the post's latest `post_edits.id`, NULL when unedited. */
    val editId: UUID?,
    /** Post author → `embedded_post_author_id` (erasure linkage only; never serialized). */
    val authorId: UUID,
)

open class ChatRepository(
    private val dataSource: DataSource,
) {
    /**
     * Create-or-return a 1:1 conversation between [callerId] and [recipientId].
     *
     * Order of operations per spec scenarios + design.md § D1:
     *  1. Self-DM rejection — runs BEFORE any DB call (so the user-pair lock is never taken
     *     for a self-DM attempt; verifiable via `pg_locks` introspection per spec).
     *  2. Open transaction.
     *  3. Take per-user-pair advisory lock (canonical-ordered via LEAST/GREATEST).
     *  4. Recipient-existence check on RAW `users` (no shadow-ban oracle — see design.md § D9).
     *  5. Bidirectional block check — 403 via [BlockedException] if hit.
     *  6. Lookup existing 1:1 conversation between the canonical pair.
     *  7. If found: return with `wasCreated = false`.
     *  8. If not: INSERT conversation, take per-conversation advisory lock, INSERT both
     *     participants (slot 1 = caller, slot 2 = recipient), commit, return with
     *     `wasCreated = true`.
     */
    fun findOrCreate1to1(
        callerId: UUID,
        recipientId: UUID,
    ): CreateConversationOutcome {
        if (callerId == recipientId) throw SelfDmException()
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                acquireUserPairLock(conn, callerId, recipientId)

                if (!recipientExistsRaw(conn, recipientId)) throw RecipientNotFoundException()

                if (isBlockedBidirectional(conn, callerId, recipientId)) throw BlockedException()

                val existingId = findExisting1to1ConversationId(conn, callerId, recipientId)
                if (existingId != null) {
                    val conv = loadConversation(conn, existingId) ?: throw ConversationNotFoundException()
                    val parts = loadParticipants(conn, existingId)
                    conn.commit()
                    return CreateConversationOutcome(conv, parts, wasCreated = false)
                }

                val createdConv = insertConversation(conn, createdBy = callerId)
                acquireConversationLock(conn, createdConv.id)
                insertParticipant(conn, createdConv.id, callerId, slot = 1)
                insertParticipant(conn, createdConv.id, recipientId, slot = 2)
                val parts = loadParticipants(conn, createdConv.id)
                conn.commit()
                return CreateConversationOutcome(createdConv, parts, wasCreated = true)
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    /**
     * List the caller's active conversations.
     *
     * Block-exclusion lint annotation (in function body below): this method's body
     * intentionally does NOT carry a bidirectional `user_blocks` NOT-IN. Per
     * `docs/02-Product.md:234`, "Existing conversations remain visible in history" applies
     * to the list view. The marker tells `BlockExclusionJoinRule` to skip its automatic
     * enforcement on `JOIN visible_users`.
     *
     * A conversation without messages is listed only for its creator (#489): opening a chat and leaving must not put a
     * row in the other person's list. [findMyConversation] has no such rule.
     *
     * [query] (already normalised by the route; null = no filter) matches part of the partner's username or display
     * name. It reads the `visible_users` columns before the placeholder COALESCE, so a hidden partner has NULL names and
     * never matches. `strpos` matches literally: there is no wildcard to escape.
     */
    fun listMyConversations(
        viewerId: UUID,
        cursor: ConversationsCursor?,
        limit: Int,
        query: String? = null,
    ): List<ConversationListRow> {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        val conditions =
            buildList {
                add("(c.last_message_at IS NOT NULL OR c.created_by = me.user_id)")
                if (query != null) add("(strpos(LOWER(u.username), LOWER(?)) > 0 OR strpos(LOWER(u.display_name), LOWER(?)) > 0)")
                if (cursor != null) {
                    // NULLS-LAST keyset pagination. The list is ordered:
                    //   last_message_at DESC NULLS LAST, created_at DESC, id DESC
                    // Two branches:
                    //   (a) cursor.lastMessageAt non-null => still inside the "messages exist"
                    //       block. Continue inside that block, OR jump into the NULL tail.
                    //   (b) cursor.lastMessageAt null => already in the NULL tail block. Continue
                    //       past the cursor row using (created_at, id) DESC.
                    add(
                        if (cursor.lastMessageAt != null) {
                            "((c.last_message_at, c.created_at, c.id) < (?, ?, ?) OR c.last_message_at IS NULL)"
                        } else {
                            "(c.last_message_at IS NULL AND (c.created_at, c.id) < (?, ?))"
                        },
                    )
                }
            }
        val sql =
            withLastMessage(
                CONVERSATION_LIST_SELECT +
                    conditions.joinToString(prefix = "\n WHERE ", separator = "\n   AND ") +
                    "\n ORDER BY c.last_message_at DESC NULLS LAST, c.created_at DESC, c.id DESC" +
                    "\n LIMIT ?",
            )
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, viewerId)
                ps.setObject(i++, viewerId)
                if (query != null) {
                    ps.setString(i++, query)
                    ps.setString(i++, query)
                }
                if (cursor != null) {
                    if (cursor.lastMessageAt != null) {
                        ps.setTimestamp(i++, Timestamp.from(cursor.lastMessageAt))
                        ps.setTimestamp(i++, Timestamp.from(cursor.createdAt))
                        ps.setObject(i++, cursor.id)
                    } else {
                        ps.setTimestamp(i++, Timestamp.from(cursor.createdAt))
                        ps.setObject(i++, cursor.id)
                    }
                }
                ps.setInt(i, limit)
                ps.executeQuery().use { rs ->
                    val out = mutableListOf<ConversationListRow>()
                    while (rs.next()) out += rs.toConversationListRow()
                    return out
                }
            }
        }
    }

    /**
     * How many of the viewer's conversations the list would return with `unread_count > 0`, capped at
     * [UNREAD_COUNT_CAP] (`GET /api/v1/conversations/unread-count`, the Pesan nav badge, chat-bottom-nav-section D4).
     * It wraps [CONVERSATION_LIST_SELECT], so "unread" is the list's own rule and the two cannot disagree: a block either
     * way and a shadow-banned partner count 0, redacted messages never count, and a conversation either person left is
     * not joined. It repeats the list's row filter of [listMyConversations] (a conversation with no message is listed only
     * for its creator), so the count does not depend on every send path moving `last_message_at`. The wrapper reads no
     * protected table itself; the shared literal carries the block pair.
     *
     * ponytail: one full traversal of the viewer's active conversations per call. If it measures slow, prefilter on
     * `c.last_message_at > COALESCE(me.last_read_at, '-infinity')`, but only once the send update writes
     * `GREATEST(last_message_at, NOW())`: as it stands two sends in flight can commit it out of order, and with a
     * mark-read between them the prefilter would drop a conversation that has an unread message.
     */
    fun countUnreadConversations(viewerId: UUID): Int {
        val sql =
            "SELECT COUNT(*) FROM (SELECT 1 FROM (\n$CONVERSATION_LIST_SELECT\n) l " +
                "WHERE l.unread_count > 0 AND (l.conv_last_message_at IS NOT NULL OR l.conv_created_by = l.viewer_id) " +
                "LIMIT $UNREAD_COUNT_CAP) capped"
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, viewerId)
                ps.setObject(2, viewerId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    return rs.getInt(1)
                }
            }
        }
    }

    /**
     * One of the caller's active conversations by id (`GET /api/v1/conversations/{conversation_id}`, the
     * actor-less `chat_message_redacted` deep-link): the [listMyConversations] SELECT narrowed to `c.id`,
     * so the participant joins, the partner masking and the no-block-filter posture cannot drift from the
     * list. `null` when the conversation is unknown OR the caller is not an active participant (never
     * joined, or left) — the route collapses both to one 404.
     *
     * `chat-thread-header-menu`: the one read that also carries the partner's city, through the profile's
     * [personCitySql] (which hides it after a block either way, though the conversation itself stays readable).
     */
    fun findMyConversation(
        viewerId: UUID,
        conversationId: UUID,
    ): ConversationListRow? {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        val sql =
            "SELECT conv.*, ${personCitySql(personId = "conv.partner_id", viewerId = "conv.viewer_id")}" +
                " AS partner_location_city FROM (" + withLastMessage("$CONVERSATION_LIST_SELECT\n WHERE c.id = ?") +
                ") conv"
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, viewerId)
                ps.setObject(2, viewerId)
                ps.setObject(3, conversationId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return rs.toConversationListRow().copy(partnerLocationCity = rs.getString("partner_location_city"))
                }
            }
        }
    }

    /**
     * Marks [conversationId] read for [viewerId] (`PATCH /api/v1/chat/{conversation_id}/read`). `null` when no active row
     * matched (unknown conversation, never joined, or left): the route collapses all three to one 404.
     *
     * One transaction (`chat-read-receipts` design D4): lock the caller's row and read its old shared cursor, then one
     * UPDATE. `last_read_at` always moves; `receipt_read_at` moves only while the caller's switch is on and no block
     * exists either way (marking one's own history read stays allowed after a block). `GREATEST` ignores a NULL, so
     * neither value moves backwards. Only when the shared cursor moved does it run [partnerFacingValue].
     *
     * ponytail: server clock, not a client-supplied bound. A send whose transaction started before this `NOW()` but
     * commits after it lands at or below the cursors (a milliseconds window; the open thread still shows it via
     * realtime). Upgrade path: take the newest rendered message id and bound by its `created_at`.
     *
     * ponytail: every call writes a new row version, even when nothing is unread (not rate-limited, by spec). The
     * blast radius is the caller's own row (a primary-key HOT update; both cursors are unindexed). The extra read runs
     * whenever the shared cursor moved, which `NOW()` makes nearly every call while the switch is on and no block exists.
     * A publish needs a partner message past the old cursor, so publishes never outnumber the partner's sends. If a
     * client ever loops it, skip the write when no partner message is newer than `last_read_at`.
     */
    fun markRead(
        conversationId: UUID,
        viewerId: UUID,
    ): MarkReadResult? {
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                val oldCursor =
                    conn.prepareStatement(SQL_LOCK_OWN_ROW).use { ps ->
                        ps.setObject(1, conversationId)
                        ps.setObject(2, viewerId)
                        ps.executeQuery().use { rs ->
                            if (!rs.next()) {
                                conn.rollback()
                                return null
                            }
                            rs.getTimestamp(1)?.toInstant()
                        }
                    }
                val newCursor =
                    conn.prepareStatement(SQL_MARK_READ).use { ps ->
                        ps.setObject(1, viewerId)
                        ps.setObject(2, viewerId)
                        ps.setObject(3, viewerId)
                        ps.setObject(4, viewerId)
                        ps.setObject(5, conversationId)
                        ps.setObject(6, viewerId)
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getTimestamp(1)?.toInstant()
                        }
                    }
                val publish =
                    if (newCursor != null && newCursor != oldCursor) {
                        partnerFacingValue(conn, conversationId, viewerId, oldCursor, newCursor)
                    } else {
                        null
                    }
                conn.commit()
                return MarkReadResult(readThroughToPublish = publish)
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    /**
     * The value the other participant would see after [readerId]'s shared cursor moved from [oldCursor] to [newCursor]:
     * the newest of the other participant's own messages at or before [newCursor], when it differs from the one at or
     * before [oldCursor]. `null` (publish nothing) unless that participant is active, in `visible_users` with the switch
     * on, and no block exists in either direction. The block check is the query's own, not inferred from the cursor.
     */
    internal fun partnerFacingValue(
        conn: Connection,
        conversationId: UUID,
        readerId: UUID,
        oldCursor: Instant?,
        newCursor: Instant,
    ): Instant? =
        conn.prepareStatement(SQL_PUBLISH_TARGET).use { ps ->
            ps.setTimestamp(1, oldCursor?.let(Timestamp::from))
            ps.setTimestamp(2, Timestamp.from(newCursor))
            ps.setObject(3, conversationId)
            ps.setObject(4, readerId)
            ps.setObject(5, readerId)
            ps.setObject(6, readerId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                val before = rs.getTimestamp(1)?.toInstant()
                val after = rs.getTimestamp(2)?.toInstant()
                after?.takeIf { it != before }
            }
        }

    private fun ResultSet.toConversationListRow(): ConversationListRow =
        ConversationListRow(
            conversation =
                ConversationRow(
                    id = getObject("conv_id", UUID::class.java),
                    createdAt = getTimestamp("conv_created_at").toInstant(),
                    createdBy = getObject("conv_created_by", UUID::class.java),
                    lastMessageAt = getTimestamp("conv_last_message_at")?.toInstant(),
                ),
            partnerId = getObject("partner_id", UUID::class.java),
            partnerUsername = getString("partner_username"),
            partnerDisplayName = getString("partner_display_name"),
            partnerIsPremium = getBoolean("partner_is_premium"),
            unreadCount = getInt("unread_count"),
            lastMessage =
                getTimestamp("lm_created_at")?.let { createdAt ->
                    LastMessagePreview(
                        content = getString("lm_content"),
                        createdAt = createdAt.toInstant(),
                        isOwn = getBoolean("lm_is_own"),
                        isRedacted = getBoolean("lm_is_redacted"),
                    )
                },
        )

    /**
     * List messages in [conversationId] for [viewerId].
     *
     * Block-exclusion lint annotation: list-history is readable post-block per
     * `docs/02-Product.md:234`. The participant-lookup query and the messages query both
     * read raw protected tables (`conversation_participants` joins `users` indirectly via
     * the shadow-ban filter; `chat_messages` is a Repository own-content path explicitly
     * allowed in `CLAUDE.md` § Critical invariants for the chat capability). The marker
     * above tells `BlockExclusionJoinRule` to skip enforcement on this function's queries.
     *
     * Throws:
     *  - [ConversationNotFoundException] if [conversationId] does not exist in `conversations`.
     *  - [NotParticipantException] if the viewer is not an active participant.
     *
     * `embedded_post_id` projection (`chat-embedded-posts`): a source post the author has
     * since soft-deleted projects as NULL so the client renders the snapshot's deleted
     * state (`docs/02` § Embedded Post Behavior). The stored column is never rewritten.
     */
    @AllowRawPostsRead(
        "chat embed soft-delete projection: a deleted_at-only EXISTS probe on the embedded " +
            "post id; returns no posts column, and must see deleted rows that visible_posts hides",
    )
    fun listMessages(
        conversationId: UUID,
        viewerId: UUID,
        cursor: MessagesCursor?,
        limit: Int,
    ): MessagePage {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        dataSource.connection.use { conn ->
            // Existence check FIRST (404 vs 403 differential): if the conversation row is
            // absent we throw ConversationNotFoundException; if it exists but the viewer
            // isn't an active participant we throw NotParticipantException (-> 403).
            if (!conversationExists(conn, conversationId)) throw ConversationNotFoundException()
            if (!isActiveParticipant(conn, conversationId, viewerId)) throw NotParticipantException()

            val sql =
                buildString {
                    append(
                        """
                        SELECT cm.id,
                               cm.conversation_id,
                               cm.sender_id,
                               cm.content,
                               cm.created_at,
                               cm.redacted_at,
                               -- @AllowRawPostsRead on listMessages covers ONLY this deleted_at probe.
                               CASE WHEN EXISTS (
                                        SELECT 1 FROM posts p
                                         WHERE p.id = cm.embedded_post_id
                                           AND p.deleted_at IS NOT NULL
                                    ) THEN NULL
                                    ELSE cm.embedded_post_id
                               END AS embedded_post_id,
                               cm.embedded_post_snapshot,
                               cm.embedded_post_edit_id
                          FROM chat_messages cm
                         WHERE cm.conversation_id = ?
                           AND (
                                cm.sender_id = ?
                             OR NOT EXISTS (
                                    SELECT 1 FROM users u
                                     WHERE u.id = cm.sender_id
                                       AND u.is_shadow_banned = TRUE
                                )
                           )
                        """.trimIndent(),
                    )
                    if (cursor != null) {
                        append("\n   AND (cm.created_at, cm.id) < (?, ?)")
                    }
                    append("\n ORDER BY cm.created_at DESC, cm.id DESC")
                    append("\n LIMIT ?")
                }
            conn.prepareStatement(sql).use { ps ->
                var i = 1
                ps.setObject(i++, conversationId)
                ps.setObject(i++, viewerId)
                if (cursor != null) {
                    ps.setTimestamp(i++, Timestamp.from(cursor.createdAt))
                    ps.setObject(i++, cursor.id)
                }
                ps.setInt(i, limit)
                val rows =
                    ps.executeQuery().use { rs ->
                        val out = mutableListOf<ChatMessageRow>()
                        while (rs.next()) out += rs.toChatMessageRow()
                        out
                    }
                return MessagePage(rows, partnerReadThrough(conn, conversationId, viewerId))
            }
        }
    }

    /**
     * `chat-read-receipts`: the `created_at` of the newest message [viewerId] sent that the other participant has read,
     * or `null`. It reads the other participant's shared cursor (`receipt_read_at`) and is present only when both
     * switches are on, the other participant is active and in `visible_users` (neither shadow-banned nor deleted), and
     * no block exists either way. The caller's own switch is an own-row read of raw `users`, so a shadow-banned caller
     * still sees receipts. It never depends on the page cursor, so every page carries the same value.
     */
    private fun partnerReadThrough(
        conn: Connection,
        conversationId: UUID,
        viewerId: UUID,
    ): Instant? =
        conn.prepareStatement(SQL_PARTNER_READ_THROUGH).use { ps ->
            ps.setObject(1, viewerId)
            ps.setObject(2, conversationId)
            ps.setObject(3, viewerId)
            ps.setObject(4, viewerId)
            ps.setObject(5, viewerId)
            ps.setObject(6, viewerId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getTimestamp(1).toInstant() else null }
        }

    /**
     * Insert a chat message. Enforces the canonical bidirectional block check at
     * `docs/05-Implementation.md:1304-1308` via an EXPLICIT `user_blocks` query against
     * the OTHER active participant — throws [BlockedException] on hit. Active-participant
     * check + recipient resolution share a single `SELECT FROM conversation_participants`
     * (per `chat-message-notification` design § D2 — the JDBC-spy scenario forbids a
     * second SELECT for the emit step). INSERT + emit-in-tx (when supplied) + UPDATE
     * last_message_at run in ONE transaction (design.md § D3 + chat-message-notification
     * design § D5).
     *
     * Block-exclusion lint annotation (above): the participant-lookup queries against
     * `conversation_participants` (joined to `users` through the explicit block check below)
     * deliberately do NOT carry an automatic NOT-IN — the canonical 403 contract is enforced
     * by the explicit query, NOT by the auto-applied join.
     *
     * @param emitInTx optional callback invoked after the chat_messages INSERT and before
     * bumpLastMessageAt, on the SAME [Connection] inside the open transaction. Receives
     * the inserted [ChatMessageRow] and the OTHER participant's user_id (recipient). When
     * `null` the emit step is skipped entirely (e.g., shadow-banned sender). Throws from
     * the callback bubble up and roll the entire transaction back per the canonical
     * emit-failure-rolls-back-primary-write contract.
     */
    open fun sendMessage(
        conversationId: UUID,
        senderId: UUID,
        content: String?,
        embed: EmbeddedPostData? = null,
        emitInTx: ((Connection, ChatMessageRow, UUID) -> Unit)? = null,
        preInsertHookInTx: ((Connection) -> Unit)? = null,
        afterInsertHookInTx: ((Connection, ChatMessageRow) -> Unit)? = null,
    ): ChatMessageRow {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                if (!conversationExists(conn, conversationId)) throw ConversationNotFoundException()
                val activeParticipants = loadActiveParticipants(conn, conversationId)
                if (senderId !in activeParticipants) throw NotParticipantException()
                val recipientId =
                    activeParticipants.singleOrNull { it != senderId }
                        ?: throw NotParticipantException()
                if (isBlockedBidirectional(conn, senderId, recipientId)) {
                    throw BlockedException()
                }
                // Pre-INSERT hook (per content-moderation-keyword-lists spec — runs AFTER
                // block check, BEFORE chat_messages INSERT). Throwing rolls back the whole
                // transaction (no chat_messages row, no last_message_at bump, no broadcast).
                // For an embed-only send (content NULL) the service passes a null hook — the
                // snapshot content already passed moderation at post-creation time.
                preInsertHookInTx?.invoke(conn)
                val inserted = insertChatMessage(conn, conversationId, senderId, content, embed)
                val row = if (embed != null) scrubIfAuthorTombstoned(conn, inserted, embed.authorId) else inserted
                // After-INSERT hook (writes the moderation_queue row for Verdict.Flag in
                // the same transaction — tx atomicity per content-moderation-keyword-lists
                // chat-conversations spec scenario "Flag transaction is atomic"). Runs
                // BEFORE notification emit + last_message_at bump so a queue-INSERT
                // failure aborts both notification and timestamp update.
                afterInsertHookInTx?.invoke(conn, row)
                emitInTx?.invoke(conn, row, recipientId)
                bumpLastMessageAt(conn, conversationId)
                conn.commit()
                return row
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    // ---- internal helpers --------------------------------------------------

    private fun acquireUserPairLock(
        conn: Connection,
        a: UUID,
        b: UUID,
    ) {
        // Delegates to the canonical pair-lock helper — keeping a second copy of the
        // hashtext(LEAST||':'||GREATEST) formula here risked the lock keyspaces
        // silently diverging (docs/11 Pattern Registry).
        UserPairLock.acquire(conn, a, b)
    }

    private fun acquireConversationLock(
        conn: Connection,
        conversationId: UUID,
    ) {
        conn.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext(?::text))",
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.executeQuery().use { it.next() }
        }
    }

    /**
     * Recipient-existence check via RAW `users` (NOT `visible_users`) per design.md § D9 —
     * a shadow-banned recipient is a valid creation target; the 201/404 split must NOT leak
     * shadow-ban state. The in-body marker suppresses `BlockExclusionJoinRule` here because
     * the FROM-`users` query is bound to a known recipient UUID; there's no "viewer-author"
     * relationship to apply bidirectional NOT-IN against, and applying one would actually
     * create the shadow-ban oracle this design deliberately avoids.
     */
    private fun recipientExistsRaw(
        conn: Connection,
        recipientId: UUID,
    ): Boolean {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        conn.prepareStatement("SELECT 1 FROM users WHERE id = ?").use { ps ->
            ps.setObject(1, recipientId)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    /**
     * Bidirectional block lookup: returns true if EITHER (caller blocks recipient)
     * OR (recipient blocks caller). Mirrors the canonical query at
     * `docs/05-Implementation.md:1304-1308` shape, here scoped to a known user pair (not
     * "the other participant of a conversation"). Carries the four lint-required tokens
     * (`user_blocks`, `blocker_id =`, `blocked_id =`) so the rule passes naturally; this
     * is the explicit block check the chat 403 contract relies on.
     */
    private fun isBlockedBidirectional(
        conn: Connection,
        a: UUID,
        b: UUID,
    ): Boolean {
        conn.prepareStatement(
            """
            SELECT 1 FROM user_blocks
             WHERE (blocker_id = ? AND blocked_id = ?)
                OR (blocker_id = ? AND blocked_id = ?)
             LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, a)
            ps.setObject(2, b)
            ps.setObject(3, b)
            ps.setObject(4, a)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    /**
     * Test-only path that exercises the embedded-only chat-message INSERT (content NULL,
     * embedded_post_snapshot non-null) — the schema-permitted shape per
     * [`docs/05-Implementation.md:1285`](../../../../../docs/05-Implementation.md) CHECK
     * constraint. Bypasses the route-layer content-required guard (which is enforced at
     * `ChatRoutes.kt` via the `ContentEmptyException` from `contentGuard.enforce(...)` on
     * an empty `content` field) so an emit can fire on a row whose `content IS NULL` —
     * verifies the spec scenario "Embedded-only message produces null preview".
     *
     * Marked `@VisibleForTesting` (paper-trail) AND placed under `internal` visibility so
     * it cannot be reached from any production code path: callers in `:backend:ktor` 's
     * production source set will fail compilation if they attempt to invoke this method
     * (Kotlin `internal` resolves at the module boundary; the prod source set sees this
     * symbol but it is intended ONLY for the test source set's `ChatMessageNotificationTest`).
     * Future regressions where production code starts calling this hook are catchable by
     * grep on `testInsertEmbeddedOnly` in the prod source set.
     *
     * Invariants matched to [sendMessage]:
     *  - Loads active participants in ONE SELECT.
     *  - Throws [NotParticipantException] / [BlockedException] on the same paths.
     *  - Emit + INSERT + bumpLastMessageAt run in ONE transaction; emit failure rolls
     *    the entire tx back per the in-app-notifications contract.
     *
     * Block check is omitted here only because the embedded-only path is test-internal —
     * test setup MUST seed an unblocked sender/recipient pair (the parent suite's
     * pre-test cleanup is responsible).
     */
    @JvmSynthetic
    internal fun testInsertEmbeddedOnly(
        conversationId: UUID,
        senderId: UUID,
        embeddedPostSnapshotJson: String,
        emitInTx: ((Connection, ChatMessageRow, UUID) -> Unit)? = null,
    ): ChatMessageRow {
        // @allow-no-block-exclusion: chat-history-readable-after-block
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                if (!conversationExists(conn, conversationId)) throw ConversationNotFoundException()
                val activeParticipants = loadActiveParticipants(conn, conversationId)
                if (senderId !in activeParticipants) throw NotParticipantException()
                val recipientId =
                    activeParticipants.singleOrNull { it != senderId }
                        ?: throw NotParticipantException()
                val row = insertEmbeddedOnlyChatMessage(conn, conversationId, senderId, embeddedPostSnapshotJson)
                emitInTx?.invoke(conn, row, recipientId)
                bumpLastMessageAt(conn, conversationId)
                conn.commit()
                return row
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    // The embedded-post-snapshot JSON copies content that ALREADY passed Layer 1/2
    // moderation at post-creation time; `content` itself is literal NULL in this INSERT.
    @AllowContentWriteWithoutModeration("embedded_snapshot")
    private fun insertEmbeddedOnlyChatMessage(
        conn: Connection,
        conversationId: UUID,
        senderId: UUID,
        embeddedPostSnapshotJson: String,
    ): ChatMessageRow {
        conn.prepareStatement(
            """
            INSERT INTO chat_messages (conversation_id, sender_id, content, embedded_post_snapshot)
            VALUES (?, ?, NULL, ?::jsonb)
            RETURNING id, conversation_id, sender_id, content, created_at, redacted_at,
                      embedded_post_id, embedded_post_snapshot, embedded_post_edit_id
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.setObject(2, senderId)
            ps.setString(3, embeddedPostSnapshotJson)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "INSERT ... RETURNING produced no row" }
                return rs.toChatMessageRow()
            }
        }
    }

    /**
     * Load the active participant set (`left_at IS NULL`) for [conversationId] in a single
     * SELECT. Used by [sendMessage] to derive both the active-participant gate AND the
     * recipient (= the OTHER user) without issuing a second `SELECT conversation_participants`
     * for the emit step (per `chat-message-notification` design § D2 — JDBC-spy scenario
     * forbids the duplicate). Returns the set of `user_id` values; caller decides whether
     * `senderId in set` (auth gate) and `set - {senderId}` (recipient).
     */
    private fun loadActiveParticipants(
        conn: Connection,
        conversationId: UUID,
    ): Set<UUID> {
        conn.prepareStatement(
            """
            SELECT user_id FROM conversation_participants
             WHERE conversation_id = ? AND left_at IS NULL
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.executeQuery().use { rs ->
                val out = mutableSetOf<UUID>()
                while (rs.next()) out += rs.getObject("user_id", UUID::class.java)
                return out
            }
        }
    }

    private fun findExisting1to1ConversationId(
        conn: Connection,
        callerId: UUID,
        recipientId: UUID,
    ): UUID? {
        // Find the conversation where both users are active participants (left_at IS NULL).
        conn.prepareStatement(
            """
            SELECT cpa.conversation_id
              FROM conversation_participants cpa
              JOIN conversation_participants cpb
                ON cpa.conversation_id = cpb.conversation_id
             WHERE cpa.user_id = ?
               AND cpa.left_at IS NULL
               AND cpb.user_id = ?
               AND cpb.left_at IS NULL
             LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, callerId)
            ps.setObject(2, recipientId)
            ps.executeQuery().use { rs ->
                return if (rs.next()) rs.getObject(1, UUID::class.java) else null
            }
        }
    }

    private fun insertConversation(
        conn: Connection,
        createdBy: UUID,
    ): ConversationRow {
        conn.prepareStatement(
            """
            INSERT INTO conversations (created_by)
            VALUES (?)
            RETURNING id, created_at, created_by, last_message_at
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, createdBy)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "INSERT ... RETURNING produced no row" }
                return ConversationRow(
                    id = rs.getObject("id", UUID::class.java),
                    createdAt = rs.getTimestamp("created_at").toInstant(),
                    createdBy = rs.getObject("created_by", UUID::class.java),
                    lastMessageAt = rs.getTimestamp("last_message_at")?.toInstant(),
                )
            }
        }
    }

    private fun insertParticipant(
        conn: Connection,
        conversationId: UUID,
        userId: UUID,
        slot: Int,
    ) {
        conn.prepareStatement(
            "INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, ?)",
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.setObject(2, userId)
            ps.setInt(3, slot)
            ps.executeUpdate()
        }
    }

    private fun loadConversation(
        conn: Connection,
        conversationId: UUID,
    ): ConversationRow? {
        conn.prepareStatement(
            "SELECT id, created_at, created_by, last_message_at FROM conversations WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.executeQuery().use { rs ->
                return if (rs.next()) {
                    ConversationRow(
                        id = rs.getObject("id", UUID::class.java),
                        createdAt = rs.getTimestamp("created_at").toInstant(),
                        createdBy = rs.getObject("created_by", UUID::class.java),
                        lastMessageAt = rs.getTimestamp("last_message_at")?.toInstant(),
                    )
                } else {
                    null
                }
            }
        }
    }

    private fun loadParticipants(
        conn: Connection,
        conversationId: UUID,
    ): List<ParticipantRow> {
        conn.prepareStatement(
            """
            SELECT conversation_id, user_id, slot, joined_at, left_at
              FROM conversation_participants
             WHERE conversation_id = ?
             ORDER BY slot ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.executeQuery().use { rs ->
                val out = mutableListOf<ParticipantRow>()
                while (rs.next()) {
                    out +=
                        ParticipantRow(
                            conversationId = rs.getObject("conversation_id", UUID::class.java),
                            userId = rs.getObject("user_id", UUID::class.java),
                            slot = rs.getInt("slot"),
                            joinedAt = rs.getTimestamp("joined_at").toInstant(),
                            leftAt = rs.getTimestamp("left_at")?.toInstant(),
                        )
                }
                return out
            }
        }
    }

    private fun conversationExists(
        conn: Connection,
        conversationId: UUID,
    ): Boolean {
        conn.prepareStatement("SELECT 1 FROM conversations WHERE id = ?").use { ps ->
            ps.setObject(1, conversationId)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    private fun isActiveParticipant(
        conn: Connection,
        conversationId: UUID,
        userId: UUID,
    ): Boolean {
        conn.prepareStatement(
            """
            SELECT 1 FROM conversation_participants
             WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
             LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.setObject(2, userId)
            ps.executeQuery().use { rs -> return rs.next() }
        }
    }

    // Moderation runs in ChatService's pre-insert hook (in the same tx) BEFORE this
    // sink is reached — see ChatModerationIntegrationTest's call-order source scan. The
    // embedded snapshot ([embed]) copies content that ALREADY passed Layer 1/2 moderation
    // at post-creation time, so the JSONB write needs no separate moderation pass.
    @AllowContentWriteWithoutModeration("service_layer_moderated")
    private fun insertChatMessage(
        conn: Connection,
        conversationId: UUID,
        senderId: UUID,
        content: String?,
        embed: EmbeddedPostData?,
    ): ChatMessageRow {
        conn.prepareStatement(
            """
            INSERT INTO chat_messages
                (conversation_id, sender_id, content, embedded_post_id, embedded_post_snapshot, embedded_post_edit_id,
                 embedded_post_author_id)
            VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)
            RETURNING id, conversation_id, sender_id, content, created_at, redacted_at,
                      embedded_post_id, embedded_post_snapshot, embedded_post_edit_id
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.setObject(2, senderId)
            ps.setString(3, content)
            ps.setObject(4, embed?.postId)
            ps.setString(5, embed?.snapshotJson)
            ps.setObject(6, embed?.editId)
            ps.setObject(7, embed?.authorId)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "INSERT ... RETURNING produced no row" }
                return rs.toChatMessageRow()
            }
        }
    }

    /**
     * embedded-snapshot-author-erasure (design D3): the snapshot was built from a resolver read
     * that precedes this transaction, so an author tombstone committing in between would leave a
     * pre-deletion identity that no later scrub reaches. `FOR SHARE` conflicts with every `UPDATE`
     * row lock, so this serializes against the tombstone: either the worker waits for this commit
     * (its scrub statement then sees this row) or this lock waits for the worker's commit and
     * returns the tombstoned row. Returns [row] with the scrubbed snapshot so the 201 response and
     * the after-commit broadcast carry the anonymized identity.
     *
     * The lock is taken by `id` ONLY and `deleted_at` is checked on the returned row: a locking
     * SELECT filters on its pre-wait snapshot, so a `deleted_at IS NOT NULL` predicate would drop
     * the row (and skip the wait) while the tombstone is still uncommitted.
     */
    @AllowMissingBlockJoin("erasure re-check on the message's own embedded-post author — tombstone state, not a visibility read")
    private fun scrubIfAuthorTombstoned(
        conn: Connection,
        row: ChatMessageRow,
        authorId: UUID,
    ): ChatMessageRow {
        val tombstoned =
            conn.prepareStatement(
                "SELECT username, display_name, deleted_at FROM users WHERE id = ? FOR SHARE",
            ).use { ps ->
                ps.setObject(1, authorId)
                ps.executeQuery().use { rs ->
                    if (rs.next() && rs.getTimestamp("deleted_at") != null) {
                        rs.getString("username") to rs.getString("display_name")
                    } else {
                        null
                    }
                }
            } ?: return row
        conn.prepareStatement(
            """
            UPDATE chat_messages
               SET embedded_post_snapshot = embedded_post_snapshot
                   || jsonb_build_object('authorUsername', ?::text, 'authorDisplayName', ?::text)
             WHERE id = ?
            RETURNING embedded_post_snapshot
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, tombstoned.first)
            ps.setString(2, tombstoned.second)
            ps.setObject(3, row.id)
            ps.executeQuery().use { rs ->
                check(rs.next()) { "UPDATE ... RETURNING produced no row" }
                return row.copy(embeddedPostSnapshot = Json.parseToJsonElement(rs.getString(1)))
            }
        }
    }

    private fun bumpLastMessageAt(
        conn: Connection,
        conversationId: UUID,
    ) {
        conn.prepareStatement(
            "UPDATE conversations SET last_message_at = NOW() WHERE id = ?",
        ).use { ps ->
            ps.setObject(1, conversationId)
            ps.executeUpdate()
        }
    }

    // internal: the EXPLAIN test plans SQL_PARTNER_READ_THROUGH.
    internal companion object {
        const val SQL_LOCK_OWN_ROW = """
            SELECT receipt_read_at FROM conversation_participants
             WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
             FOR UPDATE
        """

        // design D4. The block check looks at the other participant whether or not they left.
        const val SQL_MARK_READ = """
            UPDATE conversation_participants cp
               SET last_read_at = GREATEST(cp.last_read_at, NOW()),
                   receipt_read_at = CASE
                     WHEN (SELECT u.read_receipts_enabled FROM users u WHERE u.id = ?)
                      AND NOT EXISTS (
                            SELECT 1
                              FROM conversation_participants o
                              JOIN user_blocks b
                                ON (b.blocker_id = ? AND b.blocked_id = o.user_id)
                                OR (b.blocker_id = o.user_id AND b.blocked_id = ?)
                             WHERE o.conversation_id = cp.conversation_id AND o.user_id <> ?)
                     THEN GREATEST(cp.receipt_read_at, NOW())
                     ELSE cp.receipt_read_at
                   END
             WHERE cp.conversation_id = ? AND cp.user_id = ? AND cp.left_at IS NULL
            RETURNING cp.receipt_read_at
        """

        // design D5. `<= NULL` matches nothing, so a first move compares against NULL.
        const val SQL_PUBLISH_TARGET = """
            SELECT (SELECT m.created_at FROM chat_messages m
                     WHERE m.conversation_id = p.conversation_id AND m.sender_id = p.user_id AND m.created_at <= ?
                     ORDER BY m.created_at DESC LIMIT 1),
                   (SELECT m.created_at FROM chat_messages m
                     WHERE m.conversation_id = p.conversation_id AND m.sender_id = p.user_id AND m.created_at <= ?
                     ORDER BY m.created_at DESC LIMIT 1)
              FROM conversation_participants p
              JOIN visible_users vu ON vu.id = p.user_id AND vu.read_receipts_enabled
             WHERE p.conversation_id = ?
               AND p.user_id <> ?
               AND p.left_at IS NULL
               AND NOT EXISTS (
                     SELECT 1 FROM user_blocks b
                      WHERE (b.blocker_id = ? AND b.blocked_id = p.user_id)
                         OR (b.blocker_id = p.user_id AND b.blocked_id = ?))
        """

        /** design D2, canonical in docs/05 § "Read receipts". Index: a backward scan from the bound. */
        const val SQL_PARTNER_READ_THROUGH = """
            SELECT m.created_at
              FROM conversation_participants p
              JOIN visible_users vu ON vu.id = p.user_id AND vu.read_receipts_enabled
              JOIN chat_messages m
                ON m.conversation_id = p.conversation_id
               AND m.sender_id = ?
               AND m.created_at <= p.receipt_read_at
             WHERE p.conversation_id = ?
               AND p.user_id <> ?
               AND p.left_at IS NULL
               -- own-row read of raw users: a shadow-banned caller still sees receipts
               AND (SELECT u.read_receipts_enabled FROM users u WHERE u.id = ?)
               AND NOT EXISTS (
                     SELECT 1 FROM user_blocks b
                      WHERE (b.blocker_id = ? AND b.blocked_id = p.user_id)
                         OR (b.blocker_id = p.user_id AND b.blocked_id = ?))
             ORDER BY m.created_at DESC
             LIMIT 1
        """
    }

    private fun ResultSet.toChatMessageRow(): ChatMessageRow =
        ChatMessageRow(
            id = getObject("id", UUID::class.java),
            conversationId = getObject("conversation_id", UUID::class.java),
            senderId = getObject("sender_id", UUID::class.java),
            content = getString("content"),
            createdAt = getTimestamp("created_at").toInstant(),
            redactedAt = getTimestamp("redacted_at")?.toInstant(),
            embeddedPostId = getObject("embedded_post_id", UUID::class.java),
            embeddedPostSnapshot =
                getString("embedded_post_snapshot")?.let { Json.parseToJsonElement(it) },
            embeddedPostEditId = getObject("embedded_post_edit_id", UUID::class.java),
        )
}
