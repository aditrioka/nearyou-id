package id.nearyou.app.guest

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.auth.configureGuestJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.AppJson
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsGuestRepository
import id.nearyou.app.timeline.TimelineReadRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * Who and what a guest may see (`guest-global-feed` § "Guest feed never shows more than a signed-in
 * stranger sees"), against the real views. Posts are dated tomorrow so they top the shared test
 * database, and every "absent" case has an older visible control post: an empty feed cannot pass.
 */
@Tags("database")
class JdbcPostsGuestRepositoryTest : StringSpec({
    val dataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = TestDb.url
                username = TestDb.user
                password = TestDb.password
                maximumPoolSize = 2
                initializationFailTimeout = -1
            },
        )
    val repository = JdbcPostsGuestRepository(dataSource)
    val tomorrow = Instant.now().truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.DAYS)
    val seededUsers = mutableListOf<UUID>()

    fun execute(
        sql: String,
        vararg args: Any?,
    ) = dataSource.connection.use { conn ->
        conn.prepareStatement(sql).use { ps ->
            args.forEachIndexed { i, arg -> ps.setObject(i + 1, arg) }
            ps.executeUpdate()
        }
    }

    fun seedUser(
        shadowBanned: Boolean = false,
        privateProfile: Boolean = false,
        subscription: String = "free",
        flipAt: Instant? = null,
        deleted: Boolean = false,
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource, shadowBanned = shadowBanned)
        seededUsers += id
        execute(
            "UPDATE users SET private_profile_opt_in = ?, subscription_status = ?, privacy_flip_scheduled_at = ?, " +
                "deleted_at = ? WHERE id = ?",
            privateProfile,
            subscription,
            flipAt?.let(Timestamp::from),
            if (deleted) Timestamp.from(Instant.now()) else null,
            id,
        )
        return id
    }

    /** [order] 0 is the newest. */
    fun seedPost(
        author: UUID,
        order: Long = 0,
    ): UUID = PostEditsTestSupport.seedPost(dataSource, author, createdAt = tomorrow.minusSeconds(order))

    fun feedIds(): List<UUID> = repository.newest(GuestTimelineService.PAGE_SIZE).map { it.id }

    /** Seeds a newer post per author plus one older control post, then checks who is on the feed. */
    fun expectVisible(
        visible: Boolean,
        vararg authors: Pair<String, UUID>,
    ) {
        val control = seedPost(seedUser(), order = 60)
        val posts = authors.map { (name, author) -> name to seedPost(author) }
        val ids = feedIds()
        ids shouldContain control
        posts.forEach { (name, id) -> withClue(name) { (id in ids) shouldBe visible } }
    }

    afterTest {
        seededUsers.forEach { execute("DELETE FROM post_replies WHERE author_id = ?", it) }
        seededUsers.forEach {
            PostEditsTestSupport.deletePostsByAuthor(dataSource, it)
            PostEditsTestSupport.deleteUser(dataSource, it)
        }
        seededUsers.clear()
    }
    afterSpec { dataSource.close() }

    "the ten newest of twelve, newest first" {
        val author = seedUser()
        val posts = (0L until 12L).map { seedPost(author, order = it) }
        feedIds() shouldBe posts.take(10)
    }

    "posts from the same instant are ordered by id, descending" {
        val author = seedUser()
        val posts = List(5) { seedPost(author) }
        // Postgres compares UUIDs as unsigned bytes, the same order as their text form; java.util.UUID does not.
        feedIds().take(5) shouldBe posts.sortedByDescending { it.toString() }
    }

    "shadow-banned and deleted authors are absent" {
        expectVisible(
            false,
            "shadow-banned" to seedUser(shadowBanned = true),
            "deleted account" to seedUser(deleted = true),
        )
    }

    "auto-hidden and deleted posts are absent" {
        val author = seedUser()
        val control = seedPost(author, order = 60)
        val hidden = seedPost(author).also { execute("UPDATE posts SET is_auto_hidden = TRUE WHERE id = ?", it) }
        val deleted = seedPost(author).also { execute("UPDATE posts SET deleted_at = now() WHERE id = ?", it) }
        val ids = feedIds()
        ids shouldContain control
        ids shouldNotContain hidden
        ids shouldNotContain deleted
    }

    "effectively private authors are absent" {
        val inTwoDays = Instant.now().plus(2, ChronoUnit.DAYS)
        expectVisible(
            false,
            "Premium" to seedUser(privateProfile = true, subscription = "premium_active"),
            "Premium in billing retry" to seedUser(privateProfile = true, subscription = "premium_billing_retry"),
            "lapsed, inside the 72-hour window" to seedUser(privateProfile = true, flipAt = inTwoDays),
        )
    }

    "authors whose privacy does not apply are present" {
        expectVisible(
            true,
            "Free with the setting on" to seedUser(privateProfile = true),
            "lapsed, window over" to seedUser(privateProfile = true, flipAt = Instant.now().minusSeconds(60)),
            "Premium without the setting" to seedUser(subscription = "premium_active"),
        )
    }

    // A guest follows nobody, so the follower exemption of the signed-in Global feed never applies.
    "a private author's post shows on a follower's Global feed but not to guests" {
        val control = seedPost(seedUser(), order = 60)
        val author = seedUser(privateProfile = true, subscription = "premium_active")
        val privatePost = seedPost(author)
        val follower = seedUser()
        execute("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, author)
        val signedIn = JdbcPostsGlobalRepository(dataSource).global(follower, null, null, limit = 10).map { it.id }
        signedIn shouldContain privatePost
        signedIn shouldContain control
        feedIds() shouldContain control
        feedIds() shouldNotContain privatePost
    }

    "the reply count skips hidden repliers and deleted replies" {
        val post = seedPost(seedUser())

        fun reply(
            author: UUID,
            deletedAt: Instant? = null,
        ) = execute(
            "INSERT INTO post_replies (post_id, author_id, content, deleted_at) VALUES (?, ?, 'balasan', ?)",
            post,
            author,
            deletedAt?.let(Timestamp::from),
        )
        reply(seedUser())
        reply(seedUser(shadowBanned = true))
        reply(seedUser(), deletedAt = Instant.now())
        repository.newest(1).single().let {
            it.id shouldBe post
            it.replyCount shouldBe 1
        }
    }

    "a post carries its city and latest edit" {
        val author = seedUser()
        val post = seedPost(author)
        execute("UPDATE posts SET city_name = 'Bandung' WHERE id = ?", post)
        val edits = listOf(tomorrow.plusSeconds(10), tomorrow.plusSeconds(20))
        edits.forEach { PostEditsTestSupport.seedEdit(dataSource, post, author, "lama", editedAt = it) }
        repository.newest(1).single().let {
            it.cityName shouldBe "Bandung"
            it.editedAt shouldBe edits.last()
            it.createdAt shouldBe tomorrow
        }
    }

    "a post hidden after it was read is gone once the copy expires" {
        val author = seedUser()
        val control = seedPost(author, order = 60)
        val post = seedPost(author)
        val clock = TestTimeSource()
        val service = GuestTimelineService(repository, timeSource = clock)
        service.page().map { it.id } shouldContain post
        execute("UPDATE posts SET is_auto_hidden = TRUE WHERE id = ?", post)
        clock += 5.seconds
        val ids = service.page().map { it.id }
        ids shouldContain control
        ids shouldNotContain post
    }

    "the response body holds no author id, coordinate, distance, own-like state or photo" {
        val author = seedUser()
        val post = seedPost(author)
        execute("UPDATE posts SET image_id = 'img-guest' WHERE id = ?", post)
        val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-guest-body")
        testApplication {
            application {
                install(ContentNegotiation) { json(AppJson) }
                install(Authentication) { configureGuestJwt(keys) }
                guestTimelineRoutes(
                    GuestTimelineService(repository),
                    TimelineReadRateLimiter(InMemoryRateLimiter()),
                )
            }
            val body =
                client.get("/api/v1/guest/timeline/global") {
                    header(HttpHeaders.Authorization, "Guest ${JwtIssuer(keys).issueGuestToken()}")
                }.bodyAsText()
            body shouldContain post.toString()
            listOf(author.toString(), "authorUserId", "latitude", "longitude", "distance", "liked_by_viewer", "106.8", "image", "img-guest")
                .forEach { body shouldNotContain it }
        }
    }
})
