package id.nearyou.app.account

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import id.nearyou.app.admin.reportqueue.ReportResolutionTestSupport
import id.nearyou.app.chat.ChatRepository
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
 *  - #682: `chat_read_state.csv` carries the requester's own `last_read_at` (written by the REAL
 *    [ChatRepository.markRead]) and never the other participant's.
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

    fun storedLastReadAt(
        conv: UUID,
        user: UUID,
    ): Instant? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT last_read_at FROM conversation_participants WHERE conversation_id = ? AND user_id = ?",
            ).use { ps ->
                ps.setObject(1, conv)
                ps.setObject(2, user)
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getTimestamp(1)?.toInstant()
                }
            }
        }

    fun row(
        direction: String,
        peer: UUID,
        at: Instant,
    ) = FollowExportRow(direction, hasher.hash(peer), at)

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

        follows(requester) shouldContainExactly listOf(row("following", visible, at(1)), row("follower", visible, at(4)))
    }

    "no file points at the hidden account, and the README is the same as without one" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        seedFollow(requester, hidden, at(1))
        seedFollow(hidden, requester, at(2))
        val other = seedUser()

        val files = archiveFiles(requester)
        files.values.none { it.contains(hidden.toString()) || it.contains(hasher.hash(hidden)) } shouldBe true
        files["follows.csv"] shouldBe "direction,peer_id_hash,created_at\r\n"
        files["README.txt"] shouldBe archiveFiles(other)["README.txt"]
        files.values.none { it.contains("shadow", ignoreCase = true) } shouldBe true
    }

    "the row returns with its original timestamp once the account is visible again" {
        val requester = seedUser()
        val hidden = seedUser(shadowBanned = true)
        seedFollow(hidden, requester, at(1))
        follows(requester).shouldBeEmpty()

        exec("UPDATE users SET is_shadow_banned = FALSE WHERE id = ?", hidden)

        follows(requester) shouldContainExactly listOf(row("follower", hidden, at(1)))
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

        follows(requester) shouldContainExactly listOf(row("following", visible, at(1)), row("follower", visible, at(2)))
    }

    "the export equals the in-app followers and following lists for a mix of account states" {
        val requester = seedUser()
        val normal = seedUser()
        val suspended = seedUser(suspended = true)
        val privateAccount = seedUser().also { exec("UPDATE users SET private_profile_opt_in = TRUE WHERE id = ?", it) }
        val hidden = seedUser(shadowBanned = true)
        val deleted = seedUser(deleted = true)
        val blocked = seedUser()
        listOf(normal, suspended, privateAccount, hidden, deleted, blocked).forEachIndexed { i, peer ->
            seedFollow(requester, peer, at(2 * i))
            seedFollow(peer, requester, at(2 * i + 1))
        }
        seedBlock(requester, blocked)

        val inApp =
            followsRepo.listFollowers(requester, requester, null, null, LIST_LIMIT).map { row("follower", it.userId, it.createdAt) } +
                followsRepo.listFollowing(requester, requester, null, null, LIST_LIMIT).map { row("following", it.userId, it.createdAt) }
        // Not vacuous: normal, suspended and private in both directions.
        inApp.size shouldBe 6

        follows(requester) shouldContainExactlyInAnyOrder inApp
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
            listOf(normal to at(1), hidden to at(2), deleted to at(3)).map { (id, t) -> BlockExportRow(hasher.hash(id), t) }
        exported shouldContainExactlyInAnyOrder
            blocksRepo.listOutbound(requester, null, null, LIST_LIMIT).map { BlockExportRow(hasher.hash(it.blockedId), it.createdAt) }
    }

    // ---- own chat read state (#682) ----------------------------------------

    "own read state is exported; a conversation never marked read has an empty value" {
        val requester = seedUser()
        val read = seedConversation(requester, seedUser(), at(1))
        val neverRead = seedConversation(requester, seedUser(), at(2))
        chatRepo.markRead(read, requester) shouldBe true
        val readAt = storedLastReadAt(read, requester)
        readAt shouldNotBe null

        val files = archiveFiles(requester)
        files["chat_read_state.csv"] shouldBe "conversation_id,last_read_at\r\n$read,$readAt\r\n$neverRead,\r\n"
        files["manifest.json"]!! shouldContain "\"chat_read_state.csv\""
        files["README.txt"]!! shouldContain "chat_read_state.csv"
        files["README.txt"]!! shouldContain "kosong = belum pernah tercatat dibaca"
    }

    "the other person's read state is in no file of the requester's archive" {
        val requester = seedUser()
        val peer = seedUser()
        val conv = seedConversation(requester, peer)
        chatRepo.markRead(conv, peer) shouldBe true
        val peerReadAt = storedLastReadAt(conv, peer).toString()

        val mine = archiveFiles(requester)
        mine["chat_read_state.csv"] shouldBe "conversation_id,last_read_at\r\n$conv,\r\n"
        mine.values.forEach { it shouldNotContain peerReadAt }
        // Positive control: the same timestamp IS in the peer's own archive.
        archiveFiles(peer)["chat_read_state.csv"] shouldBe "conversation_id,last_read_at\r\n$conv,$peerReadAt\r\n"
    }

    "a conversation with a shadow-banned partner keeps the requester's own read state" {
        val requester = seedUser()
        val conv = seedConversation(requester, seedUser(shadowBanned = true))
        chatRepo.markRead(conv, requester) shouldBe true

        gatherRepo.gather(requester).chatReadState shouldContainExactly
            listOf(ChatReadStateExportRow(conv, storedLastReadAt(conv, requester)))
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
