package id.nearyou.app.admin.retention

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.infra.r2.ObjectStore
import kotlinx.coroutines.awaitCancellation
import java.sql.Date
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource
import kotlin.time.Duration

/**
 * Seeding + cleanup helpers for the `scheduled-retention-cleanup` DB-tagged
 * tests. Every row carries a unique `rc_<8hex>` prefix (username / token) so
 * per-test cleanup removes exactly the rows it created and never pollutes the
 * shared timeline/notification suites in the full multi-spec gate (MEMORY:
 * "New post-creating DB tests pollute timeline suites").
 *
 * Seed timestamps are bound as absolute [Instant]s via `Timestamp.from`; the
 * sweeps compare against the DB's `NOW()`, so the boundary cases use thresholds
 * comfortably inside / outside the window (e.g. 89d vs 91d) — never an exact
 * fencepost — to avoid the macOS-micros-vs-Linux-nanos clock false-fail
 * (MEMORY: "DB timestamp assertions false-fail in CI only").
 */
object RetentionCleanupTestSupport {
    fun hikari(): HikariDataSource {
        val url = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
        val user = System.getenv("DB_USER") ?: "postgres"
        val password = System.getenv("DB_PASSWORD") ?: "postgres"
        return HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = 2
                initializationFailTimeout = -1
            },
        )
    }

    /** A unique-per-row 8-hex tag used to prefix usernames + tokens for scoped cleanup. */
    fun tag(): String = UUID.randomUUID().toString().replace("-", "").take(8)

    /** Seed a minimal `users` row (the FK parent for tokens/notifications). */
    fun seedUser(
        dataSource: DataSource,
        tag: String,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix)
                VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "rc_$tag")
                ps.setString(3, "RC $tag")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "r${tag.take(7)}")
                ps.executeUpdate()
            }
        }
        return id
    }

    /**
     * Seed a `refresh_tokens` row with explicit `expires_at` / `last_used_at`
     * (nullable) / `revoked_at` (nullable) offsets relative to now. The
     * `token_hash` carries the `tag` so cleanup can target it.
     */
    fun seedRefreshToken(
        dataSource: DataSource,
        userId: UUID,
        tag: String,
        expiresAt: Instant,
        lastUsedAt: Instant?,
        revokedAt: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO refresh_tokens
                    (id, family_id, user_id, token_hash, last_used_at, revoked_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, UUID.randomUUID())
                ps.setObject(3, userId)
                ps.setString(4, "rc_${tag}_${id.toString().take(8)}")
                if (lastUsedAt != null) ps.setTimestamp(5, Timestamp.from(lastUsedAt)) else ps.setNull(5, Types.TIMESTAMP)
                if (revokedAt != null) ps.setTimestamp(6, Timestamp.from(revokedAt)) else ps.setNull(6, Types.TIMESTAMP)
                ps.setTimestamp(7, Timestamp.from(expiresAt))
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Seed a `notifications` row with an explicit `created_at` and `type`. */
    fun seedNotification(
        dataSource: DataSource,
        userId: UUID,
        createdAt: Instant,
        type: String = "post_liked",
        targetId: UUID? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO notifications (id, user_id, type, created_at, target_type, target_id) VALUES (?, ?, ?, ?, ?, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, userId)
                ps.setString(3, type)
                ps.setTimestamp(4, Timestamp.from(createdAt))
                ps.setString(5, targetId?.let { "post" })
                ps.setObject(6, targetId)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Seed a `user_fcm_tokens` row with an explicit `last_seen_at`. */
    fun seedFcmToken(
        dataSource: DataSource,
        userId: UUID,
        tag: String,
        lastSeenAt: Instant,
        platform: String = "android",
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO user_fcm_tokens (id, user_id, platform, token, last_seen_at)
                VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, userId)
                ps.setString(3, platform)
                ps.setString(4, "rc_${tag}_${id.toString().take(8)}")
                ps.setTimestamp(5, Timestamp.from(lastSeenAt))
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Seed a `login_events` row with an explicit `occurred_at` (V35). */
    fun seedLoginEvent(
        dataSource: DataSource,
        userId: UUID,
        occurredAt: Instant,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO login_events (id, user_id, occurred_at, event_type) VALUES (?, ?, ?, 'signin')",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, userId)
                ps.setTimestamp(3, Timestamp.from(occurredAt))
                ps.executeUpdate()
            }
        }
        return id
    }

    /**
     * Seed an `admin_webauthn_challenges` row with explicit `expires_at` /
     * `consumed_at` (nullable). `admin_id` stays NULL (no admin_users FK parent
     * needed; the column is nullable for pre-auth authentication ceremonies).
     */
    fun seedWebauthnChallenge(
        dataSource: DataSource,
        expiresAt: Instant,
        consumedAt: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_webauthn_challenges (id, admin_id, challenge, ceremony, expires_at, consumed_at)
                VALUES (?, NULL, ?, 'authentication', ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setBytes(2, byteArrayOf(1, 2, 3, 4))
                ps.setTimestamp(3, Timestamp.from(expiresAt))
                if (consumedAt != null) ps.setTimestamp(4, Timestamp.from(consumedAt)) else ps.setNull(4, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Seed a `moderation_queue` row with explicit `status` / `resolved_at` (nullable). */
    fun seedModerationQueueRow(
        dataSource: DataSource,
        status: String,
        resolvedAt: Instant?,
        createdAt: Instant = Instant.now(),
        targetId: UUID = UUID.randomUUID(),
        targetType: String = "post",
        trigger: String = "admin_flag",
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO moderation_queue (id, target_type, target_id, trigger, status, resolution, created_at, resolved_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, targetType)
                ps.setObject(3, targetId)
                ps.setString(4, trigger)
                ps.setString(5, status)
                ps.setString(6, if (status == "resolved") "keep" else null)
                ps.setTimestamp(7, Timestamp.from(createdAt))
                if (resolvedAt != null) ps.setTimestamp(8, Timestamp.from(resolvedAt)) else ps.setNull(8, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** Seed a `reports` row with explicit `status` / `reviewed_at` (nullable). */
    fun seedReport(
        dataSource: DataSource,
        reporterId: UUID,
        status: String,
        reviewedAt: Instant?,
        createdAt: Instant = Instant.now(),
        targetType: String = "post",
        targetId: UUID = UUID.randomUUID(),
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO reports (id, reporter_id, target_type, target_id, reason_category, status, created_at, reviewed_at)
                VALUES (?, ?, ?, ?, 'spam', ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, reporterId)
                ps.setString(3, targetType)
                ps.setObject(4, targetId)
                ps.setString(5, status)
                ps.setTimestamp(6, Timestamp.from(createdAt))
                if (reviewedAt != null) ps.setTimestamp(7, Timestamp.from(reviewedAt)) else ps.setNull(7, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    // ----- posts / post_edits / chat / image / export seeds (#548 sweeps) -----

    /**
     * Seed a `posts` row at deep-ocean coords `(-10.5, 105.0)` (no kabupaten polygon, far from
     * the timeline suites' Jakarta point). [deletedAt] NULL = live. Live rows are removed by
     * [cleanup] in the test's own `finally`, so the location-agnostic Global timeline suite never
     * sees them.
     */
    fun seedPost(
        dataSource: DataSource,
        authorId: UUID,
        deletedAt: Instant?,
        createdAt: Instant = Instant.now(),
        imageId: String? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, image_id, created_at, deleted_at)
                VALUES (?, ?, 'rc post',
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, authorId)
                if (imageId != null) ps.setString(3, imageId) else ps.setNull(3, Types.VARCHAR)
                ps.setTimestamp(4, Timestamp.from(createdAt))
                if (deletedAt != null) ps.setTimestamp(5, Timestamp.from(deletedAt)) else ps.setNull(5, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun seedReply(
        dataSource: DataSource,
        postId: UUID,
        authorId: UUID,
        deletedAt: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO post_replies (id, post_id, author_id, content, deleted_at) VALUES (?, ?, ?, 'rc reply', ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, postId)
                ps.setObject(3, authorId)
                ps.setTimestamp(4, deletedAt?.let { Timestamp.from(it) })
                ps.executeUpdate()
            }
        }
        return id
    }

    fun seedLike(
        dataSource: DataSource,
        postId: UUID,
        userId: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)").use { ps ->
                ps.setObject(1, postId)
                ps.setObject(2, userId)
                ps.executeUpdate()
            }
        }
    }

    /** Seed a `post_edits` (pre-edit snapshot) row at an explicit [editedAt]. */
    fun seedPostEdit(
        dataSource: DataSource,
        postId: UUID,
        editedBy: UUID,
        editedAt: Instant,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO post_edits (id, post_id, content_snapshot, location_snapshot, edited_at, edited_by)
                VALUES (?, ?, 'rc before', ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, postId)
                ps.setTimestamp(3, Timestamp.from(editedAt))
                ps.setObject(4, editedBy)
                ps.executeUpdate()
            }
        }
        return id
    }

    private const val CHAT_SNAPSHOT_JSON =
        """{"authorUsername":"rc","authorDisplayName":"RC","content":"rc post","cityName":null,""" +
            """"createdAt":"2026-01-01T00:00:00Z","editedAt":null}"""

    /** Seed a conversation (created by [senderId]) holding one message that embeds a post share. */
    fun seedChatEmbed(
        dataSource: DataSource,
        senderId: UUID,
        postId: UUID,
        postEditId: UUID? = null,
    ): UUID {
        val conversationId = UUID.randomUUID()
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO conversations (id, created_by) VALUES (?, ?)").use { ps ->
                ps.setObject(1, conversationId)
                ps.setObject(2, senderId)
                ps.executeUpdate()
            }
            conn.prepareStatement(
                """
                INSERT INTO chat_messages (id, conversation_id, sender_id, embedded_post_id, embedded_post_edit_id, embedded_post_snapshot)
                VALUES (?, ?, ?, ?, ?, ?::jsonb)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, conversationId)
                ps.setObject(3, senderId)
                ps.setObject(4, postId)
                if (postEditId != null) ps.setObject(5, postEditId) else ps.setNull(5, Types.OTHER)
                ps.setString(6, CHAT_SNAPSHOT_JSON)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** The embed columns of one chat message: (embedded_post_id, embedded_post_edit_id, snapshot JSON). */
    data class ChatEmbed(
        val postId: UUID?,
        val postEditId: UUID?,
        val snapshotJson: String?,
    )

    fun chatEmbed(
        dataSource: DataSource,
        messageId: UUID,
    ): ChatEmbed? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT embedded_post_id, embedded_post_edit_id, embedded_post_snapshot::text FROM chat_messages WHERE id = ?",
            ).use { ps ->
                ps.setObject(1, messageId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) {
                        null
                    } else {
                        ChatEmbed(
                            postId = rs.getObject(1, UUID::class.java),
                            postEditId = rs.getObject(2, UUID::class.java),
                            snapshotJson = rs.getString(3),
                        )
                    }
                }
            }
        }

    fun seedImageUpload(
        dataSource: DataSource,
        cfImageId: String,
        uploaderId: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO image_uploads (cf_image_id, uploader_user_id, status) VALUES (?, ?, 'attached')",
            ).use { ps ->
                ps.setString(1, cfImageId)
                ps.setObject(2, uploaderId)
                ps.executeUpdate()
            }
        }
    }

    fun imageUploadStatus(
        dataSource: DataSource,
        cfImageId: String,
    ): String? =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT status FROM image_uploads WHERE cf_image_id = ?").use { ps ->
                ps.setString(1, cfImageId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        }

    /** Seed a `data_export_requests` row with an explicit status, deadline and object key. */
    fun seedExportRequest(
        dataSource: DataSource,
        userId: UUID,
        status: String,
        downloadExpiresAt: Instant?,
        objectKey: String?,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO data_export_requests (id, user_id, status, download_expires_at, r2_object_key)
                VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, userId)
                ps.setString(3, status)
                if (downloadExpiresAt != null) ps.setTimestamp(4, Timestamp.from(downloadExpiresAt)) else ps.setNull(4, Types.TIMESTAMP)
                if (objectKey != null) ps.setString(5, objectKey) else ps.setNull(5, Types.VARCHAR)
                ps.executeUpdate()
            }
        }
        return id
    }

    /** (status, r2_object_key) of one export request. */
    fun exportRow(
        dataSource: DataSource,
        id: UUID,
    ): Pair<String, String?> =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT status, r2_object_key FROM data_export_requests WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs ->
                    check(rs.next()) { "no export row $id" }
                    rs.getString(1) to rs.getString(2)
                }
            }
        }

    /** The edited-indicator source (`POST_EDITED_AT_SQL`): NULL once a post has no edit rows. */
    fun maxEditedAt(
        dataSource: DataSource,
        postId: UUID,
    ): Instant? =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = ?").use { ps ->
                ps.setObject(1, postId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getTimestamp(1)?.toInstant()
                }
            }
        }

    fun postExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM posts WHERE id = ?", id)

    fun replyExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM post_replies WHERE id = ?", id)

    fun likeExists(
        dataSource: DataSource,
        postId: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM post_likes WHERE post_id = ?", postId)

    fun postEditExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM post_edits WHERE id = ?", id)

    /**
     * Records every delete; a key in [failingKeys] throws instead (the per-row failure path).
     * [configured] = false mimics the unconfigured `NoOpObjectStore`. [journal], when given,
     * gets `delete` appended per attempt (the worker call-order test). A key in
     * [hangingKeys] never returns (the delete-timeout path).
     */
    class FakeObjectStore(
        private val configured: Boolean = true,
        private val failingKeys: Set<String> = emptySet(),
        private val journal: MutableList<String>? = null,
        private val hangingKeys: Set<String> = emptySet(),
    ) : ObjectStore {
        val deletedKeys = mutableListOf<String>()

        override fun isConfigured(): Boolean = configured

        override suspend fun put(
            key: String,
            bytes: ByteArray,
            contentType: String,
        ) = Unit

        override suspend fun presignedGetUrl(
            key: String,
            ttl: Duration,
        ): String = "https://fake.r2.example/$key"

        override suspend fun delete(key: String) {
            journal?.add("delete")
            if (key in hangingKeys) awaitCancellation()
            check(key !in failingKeys) { "simulated object-store delete failure" }
            deletedKeys += key
        }
    }

    fun refreshTokenExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM refresh_tokens WHERE id = ?", id)

    fun loginEventExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM login_events WHERE id = ?", id)

    fun notificationExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM notifications WHERE id = ?", id)

    fun fcmTokenExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM user_fcm_tokens WHERE id = ?", id)

    fun webauthnChallengeExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM admin_webauthn_challenges WHERE id = ?", id)

    fun moderationQueueRowExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM moderation_queue WHERE id = ?", id)

    fun reportExists(
        dataSource: DataSource,
        id: UUID,
    ): Boolean = rowExists(dataSource, "SELECT 1 FROM reports WHERE id = ?", id)

    /**
     * Targeted cleanup for the tables whose rows are NOT keyed by a seeded
     * user id (webauthn challenges + moderation_queue; reports cascade with
     * their reporter user, but a test may still want to remove a survivor
     * explicitly before its user cleanup).
     */
    fun deleteRows(
        dataSource: DataSource,
        table: String,
        ids: List<UUID>,
    ) {
        if (ids.isEmpty()) return
        require(table in setOf("admin_webauthn_challenges", "moderation_queue", "reports")) { "unexpected table: $table" }
        dataSource.connection.use { conn ->
            conn.prepareStatement("DELETE FROM $table WHERE id = ANY(?)").use { ps ->
                ps.setArray(1, conn.createArrayOf("uuid", ids.toTypedArray()))
                ps.executeUpdate()
            }
        }
    }

    private fun rowExists(
        dataSource: DataSource,
        sql: String,
        id: UUID,
    ): Boolean =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs -> rs.next() }
            }
        }

    /**
     * Per-test cleanup, scoped to the rows a test seeded. Deletes the tokens /
     * notifications first, then the parent users (FK order). The user delete by
     * id ANY(?) also clears any leftover child rows via their ON DELETE CASCADE,
     * but we delete children explicitly first so a test that seeds a token under
     * a pre-existing user (none do today) would still be tidy.
     */
    fun cleanup(
        dataSource: DataSource,
        userIds: List<UUID>,
    ) {
        if (userIds.isEmpty()) return
        dataSource.connection.use { conn ->
            val arr = conn.createArrayOf("uuid", userIds.toTypedArray())
            // Content rows first: posts.author_id and post_edits.edited_by are RESTRICT. Deleting
            // a post cascades its likes / replies / edits; chat messages go with their conversation.
            listOf(
                "DELETE FROM chat_messages WHERE sender_id = ANY(?)",
                "DELETE FROM conversations WHERE created_by = ANY(?)",
                "DELETE FROM post_replies WHERE author_id = ANY(?)",
                "DELETE FROM post_edits WHERE edited_by = ANY(?)",
                "DELETE FROM posts WHERE author_id = ANY(?)",
                "DELETE FROM image_uploads WHERE uploader_user_id = ANY(?)",
                "DELETE FROM data_export_requests WHERE user_id = ANY(?)",
            ).forEach { sql ->
                conn.prepareStatement(sql).use { ps ->
                    ps.setArray(1, arr)
                    ps.executeUpdate()
                }
            }
            conn.prepareStatement("DELETE FROM refresh_tokens WHERE user_id = ANY(?)").use { ps ->
                ps.setArray(1, arr)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM notifications WHERE user_id = ANY(?)").use { ps ->
                ps.setArray(1, arr)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM user_fcm_tokens WHERE user_id = ANY(?)").use { ps ->
                ps.setArray(1, arr)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM login_events WHERE user_id = ANY(?)").use { ps ->
                ps.setArray(1, arr)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM users WHERE id = ANY(?)").use { ps ->
                ps.setArray(1, arr)
                ps.executeUpdate()
            }
        }
    }
}
