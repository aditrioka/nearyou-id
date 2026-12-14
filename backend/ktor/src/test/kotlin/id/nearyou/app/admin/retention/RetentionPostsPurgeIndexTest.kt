package id.nearyou.app.admin.retention

import id.nearyou.app.admin.retention.RetentionCleanupTestSupport.hikari
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * Pins the V46 indexes the post and post-edit purges rely on:
 *  - the soft-deleted post purge's age window
 *    ([JdbcRetentionCleanupRepository.SOFT_DELETED_POSTS_WINDOW]) → `posts_deleted_at_idx`;
 *  - the per-row FK cascade lookups the purges fire (`post_replies.post_id`,
 *    `chat_messages.embedded_post_id`, `chat_messages.embedded_post_edit_id`) → their V46 index.
 *
 * Each plans the predicate ALONE, not the full `DELETE` with its `NOT EXISTS` report probes:
 * joins make an index-toggled EXPLAIN plan-unstable (PR #599). Sequential scans are off in a
 * rolled-back transaction so the near-empty test tables still show which index the planner can
 * use.
 */
@Tags("database")
class RetentionPostsPurgeIndexTest : StringSpec({

    val dataSource = autoClose(hikari())

    fun explain(sql: String): String =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                conn.createStatement().use { it.execute("SET LOCAL enable_seqscan = off") }
                conn.prepareStatement("EXPLAIN $sql").use { ps ->
                    ps.executeQuery().use { rs -> buildString { while (rs.next()) appendLine(rs.getString(1)) } }
                }
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }

    val anyId = "'00000000-0000-0000-0000-000000000000'::uuid"

    // FROM clause, predicate, expected index
    listOf(
        Triple("posts p", JdbcRetentionCleanupRepository.SOFT_DELETED_POSTS_WINDOW, "posts_deleted_at_idx"),
        Triple("post_replies", "post_id = $anyId", "post_replies_post_id_idx"),
        Triple("chat_messages", "embedded_post_id = $anyId", "chat_messages_embedded_post_idx"),
        Triple("chat_messages", "embedded_post_edit_id = $anyId", "chat_messages_embedded_post_edit_idx"),
    ).forEach { (from, predicate, index) ->
        "the $from lookup ($predicate) is served by $index, never a seq scan" {
            val plan = explain("SELECT 1 FROM $from WHERE $predicate")
            withClue("EXPLAIN:\n$plan") {
                plan shouldContain index
                plan shouldNotContain "Seq Scan on ${from.substringBefore(' ')}"
            }
        }
    }
})
