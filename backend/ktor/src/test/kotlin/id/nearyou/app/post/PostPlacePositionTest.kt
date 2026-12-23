package id.nearyou.app.post

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.installAppStatusPages
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.db.DataSourceFactory
import id.nearyou.app.infra.db.DbConfig
import id.nearyou.app.infra.repo.JdbcModerationQueueRepository
import id.nearyou.app.infra.repo.JdbcPostRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.infra.repo.PostRepository
import id.nearyou.app.infra.repo.ShownPosition
import id.nearyou.app.moderation.ModerationList
import id.nearyou.app.moderation.ModerationListLoader
import id.nearyou.app.moderation.TextModerator
import id.nearyou.distance.JitterEngine
import id.nearyou.distance.LatLng
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.shouldBeBetween
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.Date
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.toKotlinUuid

/**
 * `coordinate-jitter` § "Posts by one author from one place share a shown position", one case per scenario.
 * Positions are synthetic and far from the seed area of the timeline specs.
 */
@OptIn(ExperimentalUuidApi::class)
@Tags("database")
class PostPlacePositionTest : StringSpec({

    val dataSource = autoClose(TestDb.runtimePool())
    val posts = JdbcPostRepository()
    val authors = mutableListOf<UUID>()

    fun serviceWith(
        repo: PostRepository = posts,
        limiter: RateLimiter = InMemoryRateLimiter(),
        source: DataSource = dataSource,
    ) = CreatePostService(
        dataSource = source,
        posts = repo,
        contentGuard = ContentLengthGuard(mapOf("post.content" to 280)),
        textModerator = TextModerator(AllowAll),
        moderationQueue = JdbcModerationQueueRepository(),
        jitterSecret = SECRET,
        areaDensityLimiter = AreaPostDensityLimiter(rateLimiter = limiter),
    )

    fun author(): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix) VALUES (?, ?, 'Place Tester', ?, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "pp_$short")
                ps.setDate(3, Date.valueOf(LocalDate.of(1995, 3, 14)))
                ps.setString(4, "q${short.take(7)}")
                ps.executeUpdate()
            }
        }
        authors += id
        return id
    }

    /** The author's stored rows, oldest first. */
    fun stored(author: UUID): List<Stored> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, ST_Y(display_location::geometry) AS lat, ST_X(display_location::geometry) AS lng,
                       ST_Distance(display_location, actual_location) AS meters
                  FROM posts WHERE author_id = ? ORDER BY created_at, id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, author)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                Stored(
                                    id = rs.getObject("id", UUID::class.java),
                                    shown = ShownPosition(rs.getDouble("lat"), rs.getDouble("lng")),
                                    meters = rs.getDouble("meters"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /** A stored post whose shown position is [metersNorth] of the test position, and its real one [actualMetersNorth]. */
    fun seedPost(
        author: UUID,
        metersNorth: Double,
        ageHours: Int,
        actualMetersNorth: Double = 0.0,
        deleted: Boolean = false,
        hidden: Boolean = false,
        id: UUID = UUID.randomUUID(),
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, created_at, deleted_at, is_auto_hidden)
                SELECT ?, ?, 'seed', ST_Project(p, ?, 0), ST_Project(p, ?, 0), NOW() - make_interval(hours => ?),
                       CASE WHEN ? THEN NOW() END, ?
                  FROM (SELECT ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography AS p) s
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, author)
                ps.setDouble(3, metersNorth)
                ps.setDouble(4, actualMetersNorth)
                ps.setInt(5, ageHours)
                ps.setBoolean(6, deleted)
                ps.setBoolean(7, hidden)
                ps.setDouble(8, LNG)
                ps.setDouble(9, LAT)
                ps.executeUpdate()
            }
        }
    }

    suspend fun CreatePostService.post(
        author: UUID,
        metersNorth: Double = 0.0,
    ) = create(author, "halo", LAT + metersNorth / METERS_PER_DEGREE, LNG, subscriptionStatus = "premium_active")

    afterEach {
        dataSource.connection.use { conn ->
            for (id in authors) {
                conn.createStatement().use { st ->
                    st.executeUpdate("DELETE FROM posts WHERE author_id = '$id'")
                    st.executeUpdate("DELETE FROM users WHERE id = '$id'")
                }
            }
        }
        authors.clear()
    }

    "posts from one position store the same shown position" {
        val author = author()
        repeat(3) { serviceWith().post(author) }

        val rows = stored(author)
        rows shouldHaveSize 3
        rows.map { it.shown }.distinct() shouldHaveSize 1
        val shift = JitterEngine.offsetByBearing(LatLng(LAT, LNG), rows.first().id.toKotlinUuid(), SECRET)
        rows.first().shown shouldBe ShownPosition(shift.lat, shift.lng)
    }

    "a post 240 m away stores the same shown position" {
        val author = author()
        serviceWith().post(author)
        val first = stored(author).single()
        serviceWith().post(author, metersNorth = 240.0)

        val rows = stored(author)
        rows.map { it.shown } shouldBe listOf(first.shown, first.shown)
        rows.last().meters shouldBeLessThanOrEqual 750.0
    }

    "a known place keeps its exact shown position when the session rounds doubles to 15 digits" {
        // The pool of the deployed server, with its one session set as the staging database is configured.
        val pooled = DataSourceFactory.create(DbConfig(TestDb.url, TestDb.user, TestDb.password, maxPoolSize = 1))
        (pooled as AutoCloseable).use {
            pooled.connection.use { conn ->
                conn.createStatement().use { it.execute("SET extra_float_digits = 0") }
            }
            val author = author()
            repeat(3) { serviceWith(source = pooled).post(author) }
            // Still the same session: the exact sum is 0.30000000000000004.
            pooled.connection.use { conn ->
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT 0.1::float8 + 0.2::float8").use { rs ->
                        rs.next()
                        rs.getDouble(1) shouldBe 0.3
                    }
                }
            }

            val rows = stored(author)
            rows shouldHaveSize 3
            rows.map { it.shown }.distinct() shouldHaveSize 1
        }
    }

    "a post 1,300 m away gets a shift of its own" {
        val author = author()
        serviceWith().post(author)
        serviceWith().post(author, metersNorth = 1_300.0)

        val (first, second) = stored(author)
        second.shown shouldNotBe first.shown
        second.meters.shouldBeBetween(50.0, 500.0, SPHEROID_MARGIN)
    }

    "a line of posts, 300 m apart: no shown position is more than 750 m from its post" {
        val author = author()
        repeat(12) { serviceWith().post(author, metersNorth = it * 300.0) }

        val rows = stored(author)
        rows shouldHaveSize 12
        rows.map { it.shown }.distinct().size shouldBeLessThan 12
        rows.forEach { it.meters shouldBeLessThanOrEqual 750.0 }
    }

    "the oldest shown position in reach is used, not the nearest" {
        val author = author()
        seedPost(author, metersNorth = 100.0, ageHours = 1)
        seedPost(author, metersNorth = 740.0, ageHours = 2)
        seedPost(author, metersNorth = 760.0, ageHours = 3)

        val created = serviceWith().post(author)

        val rows = stored(author)
        rows.single { it.id == created.id }.shown shouldBe rows[1].shown
        rows[1].meters.shouldBeBetween(740.0, 740.0, 1.0)
    }

    "of two posts with the same time, the one with the lower id is used" {
        val author = author()
        // The higher id is stored first, so the order of the rows does not give the right answer by chance.
        val (lower, higher) = List(2) { UUID.randomUUID() }.sortedBy { it.toString() }
        seedPost(author, metersNorth = 100.0, ageHours = 1, id = higher)
        seedPost(author, metersNorth = 200.0, ageHours = 1, id = lower)
        dataSource.connection.use { conn ->
            conn.createStatement().use {
                it.executeUpdate("UPDATE posts SET created_at = '2026-01-01T00:00:00Z' WHERE author_id = '$author'")
            }
        }

        serviceWith().post(author)

        val rows = stored(author)
        rows.last().shown shouldBe rows.single { it.id == lower }.shown
    }

    "only the shown position of an earlier post is compared, not its real one" {
        val (near, far) = author() to author()
        seedPost(near, metersNorth = 100.0, actualMetersNorth = 2_000.0, ageHours = 1)
        seedPost(far, metersNorth = 2_000.0, actualMetersNorth = 100.0, ageHours = 1)

        serviceWith().post(near)
        serviceWith().post(far)

        stored(near).map { it.shown }.distinct() shouldHaveSize 1
        stored(far).map { it.shown }.distinct() shouldHaveSize 2
    }

    "a deleted post and a hidden post still count" {
        for ((deleted, hidden) in listOf(true to false, false to true)) {
            val author = author()
            seedPost(author, metersNorth = 400.0, ageHours = 1, deleted = deleted, hidden = hidden)

            serviceWith().post(author)

            stored(author).map { it.shown }.distinct() shouldHaveSize 1
        }
    }

    "another author at the same position has another shown position" {
        val (one, two) = author() to author()
        serviceWith().post(one)
        serviceWith().post(two)

        stored(two).single().shown shouldNotBe stored(one).single().shown
    }

    "the density gate counts the cell of the stored shown position" {
        val author = author()
        seedPost(author, metersNorth = 700.0, ageHours = 1)
        val limiter = RecordingKeys()

        serviceWith(limiter = limiter).post(author)

        val shown = stored(author).last().shown
        AreaPostDensityLimiter.cellId(shown.lat, shown.lng) shouldNotBe AreaPostDensityLimiter.cellId(LAT, LNG)
        limiter.keys shouldContainExactly listOf(AreaPostDensityLimiter.keyFor(shown.lat, shown.lng))
    }

    "a failed lookup creates no post and does not reach the density gate" {
        val author = author()
        val limiter = RecordingKeys()
        val failing =
            object : PostRepository by posts {
                override fun findPlacePosition(
                    conn: Connection,
                    authorId: UUID,
                    lat: Double,
                    lng: Double,
                    withinMeters: Double,
                ): ShownPosition? = throw SQLException("forced lookup failure")
            }

        shouldThrow<SQLException> { serviceWith(failing, limiter).post(author) }

        stored(author).shouldBeEmpty()
        limiter.keys.shouldBeEmpty()
    }

    "a lookup that reaches its time limit gives the normal server error, without the position, and creates no post" {
        val author = author()
        val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-place")
        val token = JwtIssuer(keys).issueAccessToken(author, tokenVersion = 0)
        val limiter = RecordingKeys()
        val logger = LoggerFactory.getLogger("id.nearyou.app.Application") as Logger
        val logged = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(logged)
        try {
            testApplication {
                application {
                    install(ContentNegotiation) { json() }
                    installAppStatusPages()
                    install(Authentication) { configureUserJwt(keys, JdbcUserRepository(dataSource), Instant::now) }
                    postRoutes(serviceWith(limiter = limiter))
                }
                // The lock keeps the lookup waiting until its limit of 5 seconds. The server ends this session after 9 s,
                // so a limit that is lost or raised to 10 s fails the test.
                TestDb.migratorConnection().use { blocker ->
                    blocker.autoCommit = false
                    blocker.createStatement().use {
                        it.execute("SET LOCAL lock_timeout = '5s'")
                        it.execute("SET LOCAL idle_in_transaction_session_timeout = '9s'")
                        it.execute("LOCK TABLE posts IN ACCESS EXCLUSIVE MODE")
                    }
                    val stopped =
                        client.post("/api/v1/posts") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                            contentType(ContentType.Application.Json)
                            setBody("""{"content":"halo","latitude":-10.6123,"longitude":103.2123}""")
                        }
                    stopped.status shouldBe HttpStatusCode.InternalServerError
                    stopped.bodyAsText() shouldBe """{"error":{"code":"internal_error","message":"Internal server error"}}"""
                    blocker.rollback()
                }
            }
        } finally {
            logger.detachAppender(logged)
        }
        val text = logged.list.joinToString("\n") { it.formattedMessage + "\n" + ThrowableProxyUtil.asString(it.throwableProxy) }
        text shouldContain "canceling statement due to user request"
        text shouldNotContain "10.6123"
        text shouldNotContain "103.2123"
        limiter.keys.shouldBeEmpty()
        stored(author).shouldBeEmpty()
    }
})

private val SECRET = ByteArray(32) { it.toByte() }
private const val LAT = -10.60
private const val LNG = 103.20
private const val METERS_PER_DEGREE = 110_610.0

// JitterEngine measures on a sphere and PostGIS on the WGS84 spheroid; near the equator they differ by up to 0.6% (#454).
private const val SPHEROID_MARGIN = 1.5

private data class Stored(val id: UUID, val shown: ShownPosition, val meters: Double)

private object AllowAll : ModerationListLoader {
    override fun load(list: ModerationList): List<String> = emptyList()

    override fun loadThreshold(): Int = 3
}

private class RecordingKeys(private val delegate: RateLimiter = InMemoryRateLimiter()) : RateLimiter by delegate {
    val keys = mutableListOf<String>()

    override fun tryAcquireByKey(
        key: String,
        capacity: Int,
        ttl: Duration,
    ): RateLimiter.Outcome {
        keys += key
        return delegate.tryAcquireByKey(key, capacity, ttl)
    }
}
