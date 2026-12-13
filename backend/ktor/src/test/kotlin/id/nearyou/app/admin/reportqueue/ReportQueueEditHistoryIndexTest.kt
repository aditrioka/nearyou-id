package id.nearyou.app.admin.reportqueue

import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.util.UUID

/**
 * Pins the report queue's `has_edit_history` predicate
 * ([ReportQueueRepository.EDIT_HISTORY_PREDICATE]) as a `post_edits` index probe, never a
 * sequential scan of `post_edits`.
 *
 * It plans the predicate ALONE against one synthetic outer report row, not the joined
 * queue query: index toggles make a joined EXPLAIN plan-unstable (PR #599). Either
 * `post_id`-leading index is accepted. Both serve the probe and tie on a near-empty
 * table, so the pick flips between local and CI (PR #631, `PostEditedAtIndexTest`).
 */
@Tags("database")
class ReportQueueEditHistoryIndexTest : StringSpec({

    val dataSource = autoClose(AdminAuthTestSupport.hikari())

    "the has_edit_history predicate is served by a post_edits index, never a seq scan (EXPLAIN on the predicate alone)" {
        val plan =
            dataSource.connection.use { conn ->
                conn.autoCommit = false
                try {
                    conn.createStatement().use { it.execute("SET LOCAL enable_seqscan = off") }
                    conn.prepareStatement(
                        "EXPLAIN SELECT 1 FROM (SELECT ?::varchar AS target_type, ?::uuid AS target_id) r " +
                            "WHERE ${ReportQueueRepository.EDIT_HISTORY_PREDICATE}",
                    ).use { ps ->
                        ps.setString(1, "post")
                        ps.setObject(2, UUID.randomUUID())
                        ps.executeQuery().use { rs -> buildString { while (rs.next()) appendLine(rs.getString(1)) } }
                    }
                } finally {
                    conn.rollback()
                    conn.autoCommit = true
                }
            }
        withClue("EXPLAIN:\n$plan") {
            (plan.contains("post_edits_post_id_idx") || plan.contains("post_edits_temporal_idx")) shouldBe true
            plan shouldNotContain "Seq Scan on post_edits"
        }
    }
})
