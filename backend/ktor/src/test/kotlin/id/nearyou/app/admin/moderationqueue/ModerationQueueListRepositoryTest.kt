package id.nearyou.app.admin.moderationqueue

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.UUID

/**
 * Repository tests for [ModerationQueueListRepository] (`admin-moderation-queue`
 * tasks 4.1): scope exclusion, filters, injection safety, keyset paging, target
 * state, report count, offending-user resolution. DB-backed; tagged `database`.
 *
 * `moderation_queue` is global, so assertions key on the ids seeded here, and
 * page-size-sensitive tests seed in a far-future `created_at` window so their
 * rows are the newest in the table.
 */
@Tags("database")
class ModerationQueueListRepositoryTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }
    val repo = ModerationQueueListRepository(dataSource)

    val seeded = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    afterEach {
        ReportQueueTestSupport.cleanup(dataSource, seeded)
        seeded.clear()
        seededAdmins.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seededAdmins.clear()
    }

    fun user(): UUID = ReportQueueTestSupport.seedUser(dataSource).also { seeded += it }

    fun post(author: UUID = user()): UUID = ReportQueueTestSupport.seedPost(dataSource, author).also { seeded += it }

    fun queue(
        targetType: String,
        targetId: UUID,
        trigger: String = "area_spam",
        status: String = "pending",
        createdAt: Instant? = null,
    ): UUID {
        // cleanup() deletes queue rows by target_id; a target with no seeded row
        // (the "gone" case) is tracked so its queue row is still swept.
        seeded += targetId
        return ReportQueueTestSupport.seedQueueRow(dataSource, targetType, targetId, trigger, status = status, createdAt = createdAt)
    }

    /** Every in-scope row (page large enough for the shared test DB). */
    fun all(q: ModerationQueueQuery = ModerationQueueQuery()) = repo.query(q.copy(pageSize = 5000)).rows

    fun rowFor(id: UUID) = all().single { it.id == id }

    "excluded triggers are never listed, even when filtered for" {
        val p = post()
        val username = queue("user", user(), trigger = "username_flagged")
        val csam = queue("post", p, trigger = "csam_detected")

        all().map { it.id } shouldNotContain username
        all().map { it.id } shouldNotContain csam
        all(ModerationQueueQuery(trigger = "username_flagged")).shouldBeEmpty()
        all(ModerationQueueQuery(trigger = "csam_detected")).shouldBeEmpty()
    }

    "every other trigger is listed, report or no report" {
        val ids =
            listOf(
                queue("post", post(), trigger = "perspective_api_high_score"),
                queue("post", post(), trigger = "uu_ite_keyword_match"),
                queue("post", post(), trigger = "area_spam"),
                queue("user", user(), trigger = "anomaly_detection"),
                queue("post", post(), trigger = "auto_hide_3_reports"),
                queue("post", post(), trigger = "admin_flag"),
            )
        all().map { it.id } shouldContainAll ids
    }

    "filters compose (status AND trigger AND target_type)" {
        val match = queue("post", post(), trigger = "area_spam", status = "pending")
        val wrongStatus = queue("post", post(), trigger = "area_spam", status = "resolved")
        val wrongTrigger = queue("post", post(), trigger = "uu_ite_keyword_match")
        val wrongType = queue("user", user(), trigger = "area_spam")

        val ids = all(ModerationQueueQuery(status = "pending", trigger = "area_spam", targetType = "post")).map { it.id }
        ids shouldContainAll listOf(match)
        listOf(wrongStatus, wrongTrigger, wrongType).forEach { ids shouldNotContain it }
    }

    "an injection-shaped filter value is a literal that matches nothing" {
        queue("post", post())
        val before = ReportQueueTestSupport.totalQueueCount(dataSource)
        all(ModerationQueueQuery(trigger = "x' OR '1'='1")).shouldBeEmpty()
        ReportQueueTestSupport.totalQueueCount(dataSource) shouldBe before
    }

    "keyset paging: 51 rows → 50 then 1, no overlap" {
        val base = Instant.parse("2097-03-01T00:00:00Z")
        val ids = (0 until 51).map { queue("post", post(), createdAt = base.plusSeconds(it.toLong())) }

        val first = repo.query(ModerationQueueQuery())
        first.rows shouldHaveSize 50
        val cursor = first.nextCursor.shouldNotBeNull()
        val second = repo.query(ModerationQueueQuery(cursor = cursor))
        // Newest-first: page 1 = the 50 newest seeded rows, page 2 starts with the oldest one.
        first.rows.map { it.id } shouldContainExactly ids.reversed().take(50)
        second.rows.first().id shouldBe ids.first()
        second.rows.map { it.id }.intersect(first.rows.map { it.id }.toSet()).shouldBeEmpty()
    }

    "target state: visible, auto-hidden, deleted, redacted, gone" {
        val visible = queue("post", post())
        val hiddenPost = post()
        ReportQueueTestSupport.exec(dataSource, "UPDATE posts SET is_auto_hidden = TRUE WHERE id = ?", hiddenPost)
        val hidden = queue("post", hiddenPost, trigger = "perspective_api_high_score")
        val deletedPost = post()
        ReportQueueTestSupport.exec(dataSource, "UPDATE posts SET deleted_at = NOW(), is_auto_hidden = TRUE WHERE id = ?", deletedPost)
        val deleted = queue("post", deletedPost, trigger = "perspective_api_high_score")
        val admin = AdminAuthTestSupport.seedAdmin(dataSource, role = "owner").id.also { seededAdmins += it }
        val message = ReportQueueTestSupport.seedChatMessage(dataSource, user()).also { seeded += it }
        ReportQueueTestSupport.exec(
            dataSource,
            "UPDATE chat_messages SET redacted_at = NOW(), redacted_by = ? WHERE id = ?",
            admin,
            message,
        )
        val redacted = queue("chat_message", message, trigger = "uu_ite_keyword_match")
        val gone = queue("user", UUID.randomUUID(), trigger = "anomaly_detection")

        rowFor(visible).targetState shouldBe TargetState.VISIBLE
        rowFor(hidden).targetState shouldBe TargetState.AUTO_HIDDEN
        rowFor(deleted).targetState shouldBe TargetState.DELETED
        rowFor(redacted).targetState shouldBe TargetState.REDACTED
        rowFor(gone).targetState shouldBe TargetState.GONE
        rowFor(gone).actionUserId.shouldBeNull()
    }

    "offending user resolves per target type; report count and notes are carried" {
        val author = user()
        val p = post(author)
        val reply = ReportQueueTestSupport.seedReply(dataSource, p, author).also { seeded += it }
        val flagged = user()
        val sender = user()
        val message = ReportQueueTestSupport.seedChatMessage(dataSource, sender).also { seeded += it }
        val qPost = queue("post", p)
        val qReply = queue("reply", reply, trigger = "uu_ite_keyword_match")
        val qUser = queue("user", flagged, trigger = "anomaly_detection")
        val qChat = queue("chat_message", message, trigger = "uu_ite_keyword_match")
        ReportQueueTestSupport.exec(dataSource, "UPDATE moderation_queue SET notes = ? WHERE id = ?", "distinct_subnets=7 window=1h", qUser)
        // UNIQUE (reporter_id, target_type, target_id): one report per reporter.
        repeat(2) { ReportQueueTestSupport.seedReport(dataSource, user(), "post", p, Instant.now().minusSeconds(it * 60L)) }

        rowFor(qPost).actionUserId shouldBe author
        rowFor(qPost).reportCount shouldBe 2
        rowFor(qReply).actionUserId shouldBe author
        rowFor(qUser).actionUserId shouldBe flagged
        rowFor(qUser).notes shouldBe "distinct_subnets=7 window=1h"
        rowFor(qUser).reportCount shouldBe 0
        rowFor(qChat).actionUserId shouldBe sender
    }
})
