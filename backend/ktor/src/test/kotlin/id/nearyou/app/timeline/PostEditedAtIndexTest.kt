package id.nearyou.app.timeline

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.infra.repo.POST_EDITED_AT_SQL
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.util.UUID

private fun hikari(): HikariDataSource =
    HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
            username = System.getenv("DB_USER") ?: "postgres"
            password = System.getenv("DB_PASSWORD") ?: "postgres"
            maximumPoolSize = 2
            initializationFailTimeout = -1
        },
    )

/**
 * Pins that the shared "is edited" fragment ([POST_EDITED_AT_SQL], timeline-card-edited-badge design D4), which
 * every timeline / profile-list / single-post read projects per row, is a `post_edits` index probe and never a
 * per-row sequential scan.
 *
 * It plans the fragment ALONE against one synthetic outer row, not a joined timeline query: index toggles make
 * a joined EXPLAIN plan-unstable (PR #599). Either `post_id`-leading index is accepted. Both serve the probe and
 * tie on a near-empty table, so the pick flips between local and CI (PR #631); the property under test is
 * "index-served", not which of two equivalent indexes wins.
 */
@Tags("database")
class PostEditedAtIndexTest : StringSpec({

    val dataSource = autoClose(hikari())

    "the shared edited-at fragment is served by a post_edits index, never a seq scan (EXPLAIN on the fragment alone)" {
        val plan =
            dataSource.connection.use { conn ->
                conn.autoCommit = false
                try {
                    conn.createStatement().use { it.execute("SET LOCAL enable_seqscan = off") }
                    conn.prepareStatement("EXPLAIN SELECT $POST_EDITED_AT_SQL FROM (SELECT ?::uuid AS id) p").use { ps ->
                        ps.setObject(1, UUID.randomUUID())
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
