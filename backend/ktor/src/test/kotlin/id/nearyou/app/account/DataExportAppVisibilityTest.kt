package id.nearyou.app.account

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import id.nearyou.app.admin.reportqueue.ReportResolutionTestSupport
import id.nearyou.app.chat.ChatRepository
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcProfilePostsRepository
import id.nearyou.app.infra.repo.JdbcUserBlockRepository
import id.nearyou.app.infra.repo.JdbcUserFollowsRepository
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayInputStream
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * `data-export-app-visibility`:
 *  - #668: `follows.csv` shows the same relationships as the in-app follow lists: a shadow-banned,
 *    deleted or blocked counterparty is left out in both directions, and a shadow-banned requester
 *    keeps a complete list. Compared with the REAL [JdbcUserFollowsRepository], so the copied rule
 *    cannot drift from the app's. `blocks.csv` keeps every row, like the REAL
 *    [JdbcUserBlockRepository.listOutbound].
 *  - #682: `chat_read_state.csv` carries the requester's own `last_read_at` and `receipt_read_at` (written by the
 *    REAL [ChatRepository.markRead]) and never the other participant's (`chat-read-receipts` added the second).
 *
 * DB-backed; tagged `database`. Cleanup per test on a pool closed LAST in `afterSpec`.
 */
@Tags("database")
class DataExportAppVisibilityTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val hasher = PeerIdHasher.fromSecret(null)
    val gatherRepo = DataExportGatherRepository(dataSource, hasher)
    val followsRepo = JdbcUserFollowsRepository(dataSource)
    val blocksRepo = JdbcUserBlockRepository(dataSource)
    val chatRepo = ChatRepository(dataSource)
    val notificationsRepo = JdbcNotificationRepository(dataSource)
    val profilePostsRepo = JdbcProfilePostsRepository(dataSource)

    val seededIds = mutableListOf<UUID>()
    afterEach {
        // Follow and block edges cascade with their users.
        ReportQueueTestSupport.cleanup(dataSource, seededIds)
        seededIds.clear()
    }

    fun seedUser(
        shadowBanned: Boolean = false,
        deleted: Boolean = false,
        suspended: Boolean = false,
    ): UUID =
        ReportResolutionTestSupport
            .seedUser(
                dataSource,
                isBanned = suspended,
                suspendedUntil = if (suspended) T0.plusSeconds(10 * 365 * 86_400L) else null,
                isShadowBanned = shadowBanned,
                deletedAt = if (deleted) Instant.now() else null,
            ).also { seededIds += it }

    fun exec(
        sql: String,
        vararg args: Any,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
                ps.executeUpdate()
            }
        }
    }

    /** A raw edge: the route refuses a hidden or blocked target, and these edges predate that state. */
    fun seedFollow(
        follower: UUID,
        followee: UUID,
        at: Instant,
    ) = exec("INSERT INTO follows (follower_id, followee_id, created_at) VALUES (?, ?, ?)", follower, followee, Timestamp.from(at))

    /** A raw block: `create` would delete the pair's follow edges, which the leftover-edge case needs. */
    fun seedBlock(
        blocker: UUID,
        blocked: UUID,
        at: Instant = T0,
    ) = exec("INSERT INTO user_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)", blocker, blocked, Timestamp.from(at))

    fun seedPost(
        author: UUID,
        autoHidden: Boolean = false,
        deleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        exec(
            "INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden, deleted_at) " +
                "VALUES (?, ?, 'halo', ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326), ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326), ?, " +
                "CASE WHEN ? THEN NOW() END)",
            id,
            author,
            autoHidden,
            deleted,
        )
        return id
    }

    fun seedLike(
        user: UUID,
        post: UUID,
        at: Instant,
    ) = exec("INSERT INTO post_likes (user_id, post_id, created_at) VALUES (?, ?, ?)", user, post, Timestamp.from(at))

    suspend fun likes(user: UUID): List<LikeExportRow> = gatherRepo.gather(user).likes

    fun seedConversation(
        a: UUID,
        b: UUID,
        joinedAt: Instant = T0,
    ): UUID {
        val conv = UUID.randomUUID()
        val sql = "INSERT INTO conversation_participants (conversation_id, user_id, slot, joined_at) VALUES (?, ?, ?, ?)"
        exec("INSERT INTO conversations (id, created_by) VALUES (?, ?)", conv, a)
        exec(sql, conv, a, 1, Timestamp.from(joinedAt))
        exec(sql, conv, b, 2, Timestamp.from(joinedAt))
        return conv
    }

    fun seedMessage(
        conv: UUID,
        sender: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        exec("INSERT INTO chat_messages (id, conversation_id, sender_id, content) VALUES (?, ?, ?, 'halo')", id, conv, sender)
        return id
    }

    /** `actor` and `target` as text, so that a missing one is stored as NULL. */
    fun seedNotification(
        recipient: UUID,
        type: String,
        at: Instant,
        actor: UUID? = null,
        targetType: String? = null,
        target: UUID? = null,
        readAt: Instant? = null,
    ) = exec(
        "INSERT INTO notifications (user_id, type, created_at, actor_user_id, target_type, target_id, read_at, body_data) " +
            "VALUES (?, ?, ?, NULLIF(?, '')::uuid, NULLIF(?, ''), NULLIF(?, '')::uuid, NULLIF(?, '')::timestamptz, '{}'::jsonb)",
        recipient,
        type,
        Timestamp.from(at),
        actor?.toString().orEmpty(),
        targetType.orEmpty(),
        target?.toString().orEmpty(),
        readAt?.toString().orEmpty(),
    )

    fun inAppNotifications(user: UUID): List<NotificationExportRow> =
        notificationsRepo
            .listByUser(user, null, null, unreadOnly = false, limit = LIST_LIMIT)
            .map { NotificationExportRow(it.type.wire, it.targetType, it.targetId?.toString(), it.createdAt, it.readAt) }
            .sortedBy { it.createdAt }

    fun storedCursor(
        column: String,
        conv: UUID,
        user: UUID,
    ): Instant? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT $column FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setObject(1, conv)
                ps.setObject(2, user)
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getTimestamp(1)?.toInstant()
                }
            }
        }

    fun storedLastReadAt(
        conv: UUID,
        user: UUID,
    ): Instant? = storedCursor("last_read_at", conv, user)

    fun storedReceiptReadAt(
        conv: UUID,
        user: UUID,
    ): Instant? = storedCursor("receipt_read_at", conv, user)

    fun row(
        owner: UUID,
        direction: String,
        peer: UUID,
        at: Instant,
    ) = FollowExportRow(direction, hasher.hash(owner, peer), at)

    suspend fun follows(user: UUID): List<FollowExportRow> = gatherRepo.gather(user).follows

    suspend fun archiveFiles(user: UUID): Map<String, String> =
        unzipArchive(DataExportArchiveService().serialize(gatherRepo.gather(user), GENERATED_AT).bytes)

    // ---- follow list (#668) ------------------------------------------------

    "a shadow-banned account is absent in both directions; unrelated rows keep direction, hash and timestamp" {
        val requester = seedUser()
        val visible = seedUser()
        val hiddenFollowee = seedUser(shadowBanned = true)
        val hiddenFollower = seedUser(shadowBanned = true)
        seedFollow(requester, visible, at(1))
        seedFollow(requester, hiddenFollowee, at(2))
        seedFollow(hiddenFollower, requester, at(3))
        seedFollow(visible, requester, at(4))

        follows(requester) shouldContainExactly
            listOf(row(requester, "following", visible, at(1)), row(requester, "follower", visible, at(4)))
    }

    "no file points at the hidden account, and README and manifest are the same as without one" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        seedFollow(requester, hidden, at(1))
        seedFollow(hidden, requester, at(2))
        val other = seedUser()

        val files = archiveFiles(requester)
        files.values.none { it.contains(hidden.toString()) || it.contains(hasher.hash(requester, hidden)) } shouldBe true
        files["follows.csv"] shouldBe "direction,peer_id_hash,created_at\r\n"
        val without = archiveFiles(other)
        files["README.txt"] shouldBe without["README.txt"]
        files["manifest.json"]!!.replace("$requester", "$other") shouldBe without["manifest.json"]
        files.values.none { it.contains("shadow", ignoreCase = true) } shouldBe true
    }

    "the row returns with its original timestamp once the account is visible again" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        seedFollow(hidden, requester, at(1))
        follows(requester).shouldBeEmpty()

        exec("UPDATE users SET is_shadow_banned = FALSE WHERE id = ?", hidden)

        follows(requester) shouldContainExactly listOf(row(requester, "follower", hidden, at(1)))
    }

    "a deleted account is absent in both directions" {
        val requester = seedUser()
        val deleted = seedUser(deleted = true)
        seedFollow(requester, deleted, at(1))
        seedFollow(deleted, requester, at(2))

        follows(requester).shouldBeEmpty()
    }

    "a leftover edge between a blocked pair is absent, whoever blocked whom" {
        val requester = seedUser()
        val blockedByRequester = seedUser()
        val blockedRequester = seedUser()
        seedFollow(requester, blockedByRequester, at(1))
        seedFollow(blockedByRequester, requester, at(2))
        seedFollow(requester, blockedRequester, at(3))
        seedFollow(blockedRequester, requester, at(4))
        // Positive control: before the blocks, all four edges are exported.
        follows(requester).size shouldBe 4

        seedBlock(requester, blockedByRequester)
        seedBlock(blockedRequester, requester)

        follows(requester).shouldBeEmpty()
    }

    "a shadow-banned requester keeps a complete follow list" {
        val requester = seedUser(shadowBanned = true)
        val visible = seedUser()
        seedFollow(requester, visible, at(1))
        seedFollow(visible, requester, at(2))

        follows(requester) shouldContainExactly
            listOf(row(requester, "following", visible, at(1)), row(requester, "follower", visible, at(2)))
    }

    "the export equals the in-app followers and following lists for a mix of account states" {
        val requester = seedUser()
        val normal = seedUser()
        val suspended = seedUser(suspended = true)
        val privateAccount = seedUser().also { exec("UPDATE users SET private_profile_opt_in = TRUE WHERE id = ?", it) }
        val hidden = seedUser(shadowBanned = true)
        val deleted = seedUser(deleted = true)
        val blocked = seedUser()
        // Newest first, so the oldest-first order of the export is not just the insert order.
        listOf(normal, suspended, privateAccount, hidden, deleted, blocked).forEachIndexed { i, peer ->
            seedFollow(requester, peer, at(100 - 2 * i))
            seedFollow(peer, requester, at(99 - 2 * i))
        }
        seedBlock(requester, blocked)
        // An edge between two other people is nobody else's data to export.
        seedFollow(normal, suspended, at(200))

        val followers = followsRepo.listFollowers(requester, requester, null, null, LIST_LIMIT)
        val following = followsRepo.listFollowing(requester, requester, null, null, LIST_LIMIT)
        val inApp =
            followers.map { row(requester, "follower", it.userId, it.createdAt) } +
                following.map { row(requester, "following", it.userId, it.createdAt) }
        // Not vacuous: normal, suspended and private in both directions.
        inApp.size shouldBe 6

        follows(requester) shouldContainExactly inApp.sortedBy { it.createdAt }
    }

    // ---- peer hashes ------------------------------------------------------

    "a peer has one hash across the files of one export and a different one in another owner's export" {
        val requester = seedUser()
        val otherOwner = seedUser()
        val followed = seedUser()
        val blocked = seedUser()
        listOf(requester, otherOwner).forEach { owner ->
            seedFollow(owner, followed, at(1))
            seedBlock(owner, blocked, at(2))
            listOf(followed, blocked).forEach { peer ->
                val conv = seedConversation(owner, peer)
                exec("INSERT INTO chat_messages (conversation_id, sender_id, content) VALUES (?, ?, ?)", conv, owner, "halo")
                exec(
                    "INSERT INTO reports (reporter_id, target_type, target_id, reason_category) VALUES (?, 'user', ?, 'spam')",
                    owner,
                    peer,
                )
            }
        }

        val mine = gatherRepo.gather(requester)
        val theirs = gatherRepo.gather(otherOwner)
        listOf(mine, theirs).forEach { export ->
            val hashes = setOf(export.follows.single().peerIdHash, export.blocks.single().blockedIdHash)
            hashes.size shouldBe 2
            export.chatMessages.map { it.peerIdHash } shouldContainExactlyInAnyOrder hashes
            export.reports.map { it.targetIdHash } shouldContainExactlyInAnyOrder hashes
        }
        mine.follows.single().peerIdHash shouldNotBe theirs.follows.single().peerIdHash
        mine.blocks.single().blockedIdHash shouldNotBe theirs.blocks.single().blockedIdHash
    }

    // ---- block list --------------------------------------------------------

    "the block list keeps hidden and deleted accounts, equal to the in-app block list" {
        val requester = seedUser()
        val normal = seedUser()
        val hidden = seedUser(shadowBanned = true)
        val deleted = seedUser(deleted = true)
        val blockedRequester = seedUser()
        seedBlock(requester, normal, at(1))
        seedBlock(requester, hidden, at(2))
        seedBlock(requester, deleted, at(3))
        seedBlock(blockedRequester, requester, at(4))

        val exported = gatherRepo.gather(requester).blocks
        exported shouldContainExactly
            listOf(normal to at(1), hidden to at(2), deleted to at(3)).map { (id, t) -> BlockExportRow(hasher.hash(requester, id), t) }
        exported shouldContainExactlyInAnyOrder
            blocksRepo
                .listOutbound(requester, null, null, LIST_LIMIT)
                .map { BlockExportRow(hasher.hash(requester, it.blockedId), it.createdAt) }
    }

    // ---- likes (read-surface-visibility-alignment) --------------------------

    fun privateAccount(): UUID =
        seedUser().also {
            exec("UPDATE users SET private_profile_opt_in = TRUE, subscription_status = 'premium_active' WHERE id = ?", it)
        }

    "the export equals the in-app liked list for a mix of authors and post states" {
        val requester = seedUser()
        val normal = seedUser()
        val followedPrivate = privateAccount().also { seedFollow(requester, it, at(0)) }
        val inGrace =
            seedUser().also {
                exec("UPDATE users SET privacy_flip_scheduled_at = NOW() + INTERVAL '1 day' WHERE id = ?", it)
            }
        val blocked = seedUser().also { seedBlock(requester, it) }
        val blockedRequester = seedUser().also { seedBlock(it, requester) }
        // Other people's follows and blocks change nothing for the requester.
        val unfollowedPrivate = privateAccount().also { seedFollow(normal, it, at(0)) }
        seedBlock(blockedRequester, normal)
        seedBlock(normal, blocked)
        val shown =
            listOf(
                seedPost(normal),
                seedPost(seedUser(suspended = true)),
                seedPost(seedUser(deleted = true)),
                seedPost(followedPrivate),
                seedPost(requester),
                seedPost(requester, autoHidden = true),
            )
        val leftOut =
            listOf(
                seedPost(seedUser(shadowBanned = true)),
                seedPost(unfollowedPrivate),
                seedPost(inGrace),
                seedPost(blocked),
                seedPost(blockedRequester),
                seedPost(normal, autoHidden = true),
                seedPost(normal, deleted = true),
            )
        // Newest first, so the oldest-first order of the export is not just the insert order.
        (shown + leftOut).forEachIndexed { i, post -> seedLike(requester, post, at(100 - i)) }
        // Someone else's like is nobody else's data to export.
        seedLike(normal, shown.first(), at(200))

        val inApp =
            profilePostsRepo
                .likedPosts(requester, null, null, LIST_LIMIT)
                .map { LikeExportRow(it.row.id, it.likedAt) }
                .sortedBy { it.createdAt }
        // Not vacuous: exactly the posts above, not only "the same as the app".
        inApp shouldContainExactly shown.mapIndexed { i, post -> LikeExportRow(post, at(100 - i)) }.reversed()

        likes(requester) shouldContainExactly inApp
    }

    "a like returns with its original timestamp once the author is visible again" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        val post = seedPost(hidden)
        seedLike(requester, post, at(1))
        likes(requester).shouldBeEmpty()

        exec("UPDATE users SET is_shadow_banned = FALSE WHERE id = ?", hidden)

        likes(requester) shouldContainExactly listOf(LikeExportRow(post, at(1)))
    }

    "likes on own posts always stay, whatever the state of the post or of the requester" {
        val requester = seedUser(shadowBanned = true)
        val posts =
            listOf(
                seedPost(requester),
                seedPost(requester, autoHidden = true),
                seedPost(requester, deleted = true),
                seedPost(seedUser()),
            )
        posts.forEachIndexed { i, post -> seedLike(requester, post, at(i)) }

        likes(requester) shouldContainExactly posts.mapIndexed { i, post -> LikeExportRow(post, at(i)) }
    }

    "the archive text does not depend on what was left out" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        val other = seedUser()
        val post = seedPost(hidden)
        val message = seedMessage(seedConversation(requester, hidden), hidden)
        seedLike(requester, post, at(1))
        seedFollow(requester, hidden, at(2))
        seedNotification(requester, "chat_message", at(3), hidden, "message", message)

        val files = archiveFiles(requester)
        files["likes.csv"] shouldBe "post_id,created_at\r\n"
        files["follows.csv"] shouldBe "direction,peer_id_hash,created_at\r\n"
        files["notifications.csv"] shouldBe "type,target_type,target_id,created_at,read\r\n"
        listOf(post, message, hidden).map { it.toString() }.plus(hasher.hash(requester, hidden)).forEach { id ->
            files.values.none { it.contains(id) } shouldBe true
        }
        val without = archiveFiles(other)
        files["README.txt"] shouldBe without["README.txt"]
        files["manifest.json"]!!.replace("$requester", "$other") shouldBe without["manifest.json"]
        val readme = files["README.txt"]!!
        Regex("sesuai daftar di aplikasi").findAll(readme).count() shouldBe 3
        readme.contains("termasuk postinganmu sendiri yang sudah dihapus") shouldBe true
    }

    // ---- notifications (read-surface-visibility-alignment) ------------------

    "the export equals the in-app notification list for a mix of senders and types" {
        val requester = seedUser()
        val normal = seedUser()
        val hidden = seedUser(shadowBanned = true)
        val deleted = seedUser(deleted = true)
        // Newest first, so the oldest-first order of the export is not just the insert order.
        val fromHidden = seedMessage(seedConversation(requester, hidden), hidden)
        listOf(normal to seedMessage(seedConversation(requester, normal), normal), hidden to fromHidden)
            .plus(deleted to seedMessage(seedConversation(requester, deleted), deleted))
            .forEachIndexed { i, (sender, message) ->
                seedNotification(requester, "chat_message", at(90 - i), sender, "message", message, readAt = if (i == 0) at(95) else null)
            }
        seedNotification(requester, "chat_message_redacted", at(80), targetType = "message", target = fromHidden)
        val own = seedMessage(seedConversation(requester, seedUser()), requester)
        seedNotification(requester, "chat_message_redacted", at(79), targetType = "message", target = own)
        seedNotification(requester, "post_liked", at(70), hidden, "post", UUID.randomUUID())
        seedNotification(requester, "followed", at(69), hidden)
        seedNotification(requester, "subscription_expired", at(60))
        seedNotification(normal, "followed", at(50), requester)

        val exported = gatherRepo.gather(requester).notifications
        exported shouldContainExactly inAppNotifications(requester)
        // Not vacuous: only the two rows about the shadow-banned sender's message are left out.
        exported.map { it.type to it.createdAt } shouldContainExactly
            listOf(
                "subscription_expired" to at(60),
                "followed" to at(69),
                "post_liked" to at(70),
                "chat_message_redacted" to at(79),
                "chat_message" to at(88),
                "chat_message" to at(90),
            )
        exported.none { it.targetId == fromHidden.toString() } shouldBe true
        exported.last().readAt shouldBe at(95)
    }

    "a shadow-banned requester's notifications are complete" {
        val requester = seedUser(shadowBanned = true)
        val peer = seedUser()
        val conv = seedConversation(requester, peer)
        seedNotification(requester, "chat_message", at(1), peer, "message", seedMessage(conv, peer))
        seedNotification(requester, "chat_message_redacted", at(2), targetType = "message", target = seedMessage(conv, requester))

        gatherRepo.gather(requester).notifications.map { it.type to it.createdAt } shouldContainExactly
            listOf("chat_message" to at(1), "chat_message_redacted" to at(2))
    }

    // ---- own chat read state (#682) ----------------------------------------

    "own read state is exported; a conversation never marked read has an empty value" {
        val requester = seedUser()
        val read = seedConversation(requester, seedUser(), at(1))
        val neverRead = seedConversation(requester, seedUser(), at(2))
        chatRepo.markRead(read, requester) shouldNotBe null
        val readAt = storedLastReadAt(read, requester)
        val receiptAt = storedReceiptReadAt(read, requester)
        readAt shouldNotBe null
        receiptAt shouldNotBe null

        val files = archiveFiles(requester)
        files["chat_read_state.csv"] shouldBe
            "conversation_id,last_read_at,receipt_read_at\r\n$read,$readAt,$receiptAt\r\n$neverRead,,\r\n"
        files["manifest.json"]!! shouldContain "\"chat_read_state.csv\""
        files["README.txt"]!! shouldContain "sesuai daftar di aplikasi"
        files["README.txt"]!! shouldContain "chat_read_state.csv"
        files["README.txt"]!! shouldContain "(last_read_at)"
        files["README.txt"]!! shouldContain "tanda dibaca (receipt_read_at)"
        files["README.txt"]!! shouldContain "Kosong = belum pernah tercatat"
        files["README.txt"]!! shouldContain "lawan chat tidak disertakan"
    }

    "the other person's read state is in no file of the requester's archive" {
        val requester = seedUser()
        val peer = seedUser()
        val conv = seedConversation(requester, peer)
        chatRepo.markRead(conv, peer) shouldNotBe null
        val peerReadAt = storedLastReadAt(conv, peer).toString()
        val peerReceiptAt = storedReceiptReadAt(conv, peer).toString()

        val mine = archiveFiles(requester)
        mine["chat_read_state.csv"] shouldBe "conversation_id,last_read_at,receipt_read_at\r\n$conv,,\r\n"
        mine.values.forEach {
            it shouldNotContain peerReadAt
            it shouldNotContain peerReceiptAt
        }
        // Positive control: the same timestamps ARE in the peer's own archive.
        archiveFiles(peer)["chat_read_state.csv"] shouldBe
            "conversation_id,last_read_at,receipt_read_at\r\n$conv,$peerReadAt,$peerReceiptAt\r\n"
    }

    "a conversation the requester left, or with a shadow-banned or deleted partner, keeps the own read state" {
        val requester = seedUser()
        val hiddenPartner = seedConversation(requester, seedUser(shadowBanned = true), at(1))
        val deletedPartner = seedConversation(requester, seedUser(deleted = true), at(2))
        val left = seedConversation(requester, seedUser(), at(3))
        val conversations = listOf(hiddenPartner, deletedPartner, left)
        conversations.forEach { chatRepo.markRead(it, requester) shouldNotBe null }
        exec("UPDATE conversation_participants SET left_at = NOW() WHERE conversation_id = ? AND user_id = ?", left, requester)

        gatherRepo.gather(requester).chatReadState shouldContainExactly
            conversations.map {
                ChatReadStateExportRow(it, storedLastReadAt(it, requester), storedReceiptReadAt(it, requester))
            }
    }

    "the shared read cursor is exported as the requester's own, and the switch is not" {
        val requester = seedUser()
        val peer = seedUser()
        val conv = seedConversation(requester, peer)
        val mine = at(5)
        val theirs = at(9)
        val cursorSql = "UPDATE conversation_participants SET receipt_read_at = ? WHERE conversation_id = ? AND user_id = ?"
        exec(cursorSql, Timestamp.from(mine), conv, requester)
        exec(cursorSql, Timestamp.from(theirs), conv, peer)
        exec("UPDATE users SET read_receipts_enabled = FALSE WHERE id = ?", requester)

        val files = archiveFiles(requester)
        files["chat_read_state.csv"] shouldBe "conversation_id,last_read_at,receipt_read_at\r\n$conv,,$mine\r\n"
        files.values.forEach {
            it shouldNotContain theirs.toString()
            it shouldNotContain "read_receipts_enabled"
            it shouldNotContain "readReceipts"
        }
    }
})

private val T0: Instant = Instant.parse("2026-01-01T00:00:00Z")
private val GENERATED_AT: Instant = Instant.parse("2026-02-01T00:00:00Z")
private const val LIST_LIMIT = 100

private fun at(minute: Int): Instant = T0.plusSeconds(60L * minute)

private fun unzipArchive(bytes: ByteArray): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null) {
            out[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
            entry = zis.nextEntry
        }
    }
    return out
}
