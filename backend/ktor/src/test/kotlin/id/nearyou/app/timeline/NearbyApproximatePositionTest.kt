package id.nearyou.app.timeline

import id.nearyou.app.TestDb
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.TimelineRow
import id.nearyou.app.infra.repo.WITHIN_RADIUS_SQL
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.UUID

/**
 * Nearby filters on and measures from a post's approximate position, its 0.01 degree cell
 * (`nearby-approximate-post-position`). The cases sit at sea, far from the posts of other specs.
 */
@Tags("database")
class NearbyApproximatePositionTest : StringSpec({

    val dataSource = autoClose(TestDb.runtimePool())
    val repository = JdbcPostsTimelineRepository(dataSource)

    fun insertUser(conn: Connection): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        conn.prepareStatement(
            """
            INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix)
            VALUES (?, ?, 'Cell Tester', '1990-01-01', ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, "cell_$short")
            ps.setString(3, "c${short.take(7)}")
            ps.executeUpdate()
        }
        return id
    }

    /** `actual_location` is 3 km away from [lat], [lng], so a case fails when the query reads it. */
    fun insertPost(
        conn: Connection,
        author: UUID,
        lat: Double,
        lng: Double,
    ): UUID {
        val id = UUID.randomUUID()
        conn.prepareStatement(
            """
            INSERT INTO posts (id, author_id, content, display_location, actual_location)
            SELECT ?, ?, 'cell', g::geography, ST_Translate(g, 0, 0.03)::geography
              FROM (SELECT ST_SetSRID(ST_MakePoint(?, ?), 4326) AS g) AS t
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, author)
            ps.setDouble(3, lng)
            ps.setDouble(4, lat)
            ps.executeUpdate()
        }
        return id
    }

    /** Runs [block] with a fresh viewer and a fresh author, then removes both and their posts. */
    fun withViewerAndAuthor(block: (conn: Connection, viewer: UUID, author: UUID) -> Unit) {
        dataSource.connection.use { conn ->
            val viewer = insertUser(conn)
            val author = insertUser(conn)
            try {
                block(conn, viewer, author)
            } finally {
                conn.createStatement().use {
                    it.executeUpdate("DELETE FROM posts WHERE author_id IN ('$viewer', '$author')")
                    it.executeUpdate("DELETE FROM users WHERE id IN ('$viewer', '$author')")
                }
            }
        }
    }

    fun nearby(
        viewer: UUID,
        lat: Double,
        lng: Double,
        radiusMeters: Int,
    ): List<TimelineRow> = repository.nearby(viewer, lat, lng, radiusMeters, cursorCreatedAt = null, cursorPostId = null, limit = 31)

    "posts in one cell are treated alike, in both arms: listed together, at the distance of the cell" {
        withViewerAndAuthor { conn, viewer, author ->
            // One cell, centre 19.9 km north of the viewer. The posts themselves are 19.4 and 20.5 km away.
            val southPart = -8.8249 to 130.0
            val northPart = -8.8151 to 130.0
            val posts =
                listOf(author, viewer).flatMap { who ->
                    listOf(southPart, northPart).map { (lat, lng) -> insertPost(conn, who, lat, lng) }
                }
            val rows = nearby(viewer, lat = -9.0, lng = 130.0, radiusMeters = 20_000)
            rows.map { it.id } shouldContainExactlyInAnyOrder posts
            rows.map { it.distanceMeters }.distinct().single() shouldBe (19_909.0 plusOrMinus 5.0)
        }
    }

    "a post is left out when its cell is out of range, although its own position is in range" {
        withViewerAndAuthor { conn, viewer, author ->
            // The post is 19.9 km away, the centre of its cell 20.5 km.
            val ids = listOf(author, viewer).map { insertPost(conn, it, lat = -8.8149, lng = 130.0) }
            val rows = nearby(viewer, lat = -8.995, lng = 130.0, radiusMeters = 20_000)
            ids.forEach { id -> rows.map { it.id } shouldNotContain id }
        }
    }

    "newer posts out of range do not use up the page, in both arms" {
        withViewerAndAuthor { conn, viewer, author ->
            // The newer posts are in a corner of the bounding box, 28 km away: only the distance check drops them.
            // They fill a whole page, so that check has to run before the LIMIT of each arm.
            val inRange =
                listOf(author, viewer).map { who ->
                    insertPost(conn, who, lat = -8.5, lng = 130.0).also {
                        repeat(31) { insertPost(conn, who, lat = -8.32, lng = 130.18) }
                    }
                }
            nearby(viewer, lat = -8.5, lng = 130.0, radiusMeters = 20_000).map { it.id } shouldContainExactlyInAnyOrder inRange
        }
    }

    // The index condition must keep every post whose cell is in range. The hardest case is a post on the far side
    // of a cell whose centre is just inside the radius, straight north, east, south or west of the viewer. At this
    // longitude all four directions need the margin of the box at 10 km; further east the box is wider than it looks.
    NearbyTimelineService.ALLOWED_RADII_M.forEach { radius ->
        "a post on the far side of a cell that is just in range is listed: $radius m" {
            withViewerAndAuthor { conn, viewer, author ->
                val (cellLat, cellLng) = -8.5 to 95.0
                // Bearing from the cell to the viewer, and the far side of the cell seen from there.
                mapOf(0 to (-0.0049 to 0.0), 90 to (0.0 to -0.0049), 180 to (0.0049 to 0.0), 270 to (0.0 to 0.0049))
                    .forEach { (bearing, far) ->
                        val id = insertPost(conn, author, cellLat + far.first, cellLng + far.second)
                        val (lat, lng) =
                            conn.prepareStatement(
                                """
                                SELECT ST_Y(v::geometry), ST_X(v::geometry)
                                  FROM (SELECT ST_Project(ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, radians(?)) AS v) AS t
                                """.trimIndent(),
                            ).use { ps ->
                                ps.setDouble(1, cellLng)
                                ps.setDouble(2, cellLat)
                                ps.setDouble(3, radius - 20.0)
                                ps.setDouble(4, bearing.toDouble())
                                ps.executeQuery().use { rs ->
                                    rs.next()
                                    rs.getDouble(1) to rs.getDouble(2)
                                }
                            }
                        withClue("viewer at bearing $bearing from the cell") {
                            nearby(viewer, lat, lng, radius).map { it.id } shouldContain id
                        }
                    }
            }
        }
    }

    "the planner expects a realistic number of posts in a busy area (issue #717)" {
        // Plans the radius filter ALONE: a joined EXPLAIN is plan-unstable (see PostEditedAtIndexTest). The posts are
        // in a temporary table, so the estimate does not depend on other specs' posts and `posts` is not analyzed.
        val plan =
            TestDb.migratorConnection().use { conn ->
                conn.createStatement().use {
                    it.execute(
                        """
                        CREATE TEMP TABLE busy_area AS
                        SELECT ST_SetSRID(ST_MakePoint(106.75 + (i / 20) * 0.0066, -6.25 + (i % 20) * 0.005), 4326)::geography
                               AS display_location
                          FROM generate_series(0, 299) AS i
                        """.trimIndent(),
                    )
                    it.execute("ANALYZE busy_area")
                }
                conn.prepareStatement("EXPLAIN SELECT 1 FROM busy_area p WHERE $WITHIN_RADIUS_SQL").use { ps ->
                    ps.bindRadiusFilter(lat = -6.2, lng = 106.8, radiusMeters = 20_000)
                    ps.executeQuery().use { rs -> buildString { while (rs.next()) appendLine(rs.getString(1)) } }
                }
            }
        withClue("EXPLAIN:\n$plan") {
            // All 300 match. The planner assumes a third of the box passes the distance check; ST_DWithin gave 1.
            Regex("""rows=(\d+)""").find(plan)!!.groupValues[1].toInt() shouldBeGreaterThan 50
        }
    }
})

private fun PreparedStatement.bindRadiusFilter(
    lat: Double,
    lng: Double,
    radiusMeters: Int,
) {
    for (offset in listOf(0, 3)) {
        setDouble(offset + 1, lng)
        setDouble(offset + 2, lat)
        setInt(offset + 3, radiusMeters)
    }
}
