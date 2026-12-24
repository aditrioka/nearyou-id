package id.nearyou.app.post

import id.nearyou.app.TestDb
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.auth.configureGuestJwt
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.AppJson
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.engagement.LikeService
import id.nearyou.app.engagement.likeRoutes
import id.nearyou.app.guest.GuestTimelineService
import id.nearyou.app.guest.guestTimelineRoutes
import id.nearyou.app.image.imageDeliveryUrls
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcPostLikeRepository
import id.nearyou.app.infra.repo.JdbcPostsFollowingRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsGuestRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcProfilePostsRepository
import id.nearyou.app.infra.repo.JdbcSinglePostRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.timeline.FollowingTimelineService
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.NearbyTimelineService
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.followingTimelineRoutes
import id.nearyou.app.timeline.globalTimelineRoutes
import id.nearyou.app.timeline.timelineRoutes
import id.nearyou.app.user.ProfilePostsService
import id.nearyou.app.user.profilePostsRoutes
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val NEARBY = "/api/v1/timeline/nearby?lat=${PostEditsTestSupport.LAT}&lng=${PostEditsTestSupport.LON}&radius_m=20000"
private const val FOLLOWING = "/api/v1/timeline/following"
private const val GLOBAL = "/api/v1/timeline/global"
private const val LIKED = "/api/v1/user/liked-posts"
private const val GUEST = "/api/v1/guest/timeline/global"

/**
 * `feed-like-count`: every wire that returns a post carries the number `GET /posts/{id}/likes/count` returns.
 *
 * Posts are dated tomorrow so they top the shared test database.
 */
@Tags("database")
class PostLikeCountTest : StringSpec({
    val dataSource = autoClose(TestDb.runtimePool())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-post-like-count")
    val issuer = JwtIssuer(keys)
    val likes =
        LikeService(
            dataSource = dataSource,
            likes = JdbcPostLikeRepository(dataSource),
            notifications = DbNotificationEmitter(JdbcNotificationRepository(dataSource)),
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = NoOpRateLimiter(),
            remoteConfig = StubRemoteConfig(),
        )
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

    fun seedUser(shadowBanned: Boolean = false): UUID =
        PostEditsTestSupport.seedUser(dataSource, shadowBanned = shadowBanned).also { seededUsers += it }

    fun seedPost(author: UUID): UUID = PostEditsTestSupport.seedPost(dataSource, author, content = "halo", createdAt = tomorrow)

    fun like(
        user: UUID,
        post: UUID,
    ) = execute("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)", post, user)

    fun follow(
        follower: UUID,
        followee: UUID,
    ) = execute("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, followee)

    fun block(
        blocker: UUID,
        blocked: UUID,
    ) = execute("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", blocker, blocked)

    fun seedReply(
        post: UUID,
        author: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        execute("INSERT INTO post_replies (id, post_id, author_id, content) VALUES (?, ?, ?, 'balasan')", id, post, author)
        return id
    }

    suspend fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                val limiter = TimelineReadRateLimiter(NoOpRateLimiter())
                val imageUrls = imageDeliveryUrls(null)
                install(ContentNegotiation) { json(AppJson) }
                install(Authentication) {
                    configureUserJwt(keys, JdbcUserRepository(dataSource), Instant::now)
                    configureGuestJwt(keys)
                }
                timelineRoutes(NearbyTimelineService(JdbcPostsTimelineRepository(dataSource)), limiter, imageUrls)
                followingTimelineRoutes(FollowingTimelineService(JdbcPostsFollowingRepository(dataSource)), limiter, imageUrls)
                globalTimelineRoutes(GlobalTimelineService(JdbcPostsGlobalRepository(dataSource)), limiter, imageUrls)
                profilePostsRoutes(ProfilePostsService(JdbcProfilePostsRepository(dataSource)), imageUrls)
                singlePostRoutes(PostReadService(JdbcSinglePostRepository(dataSource)))
                guestTimelineRoutes(GuestTimelineService(JdbcPostsGuestRepository(dataSource)), limiter)
                likeRoutes(likes)
            }
            block()
        }

    fun bearer(user: UUID) = "Bearer ${issuer.issueAccessToken(user, tokenVersion = 0)}"

    fun guest() = "Guest ${issuer.issueGuestToken()}"

    suspend fun ApplicationTestBuilder.read(
        path: String,
        authorization: String,
    ): JsonObject {
        val response = client.get(path) { header(HttpHeaders.Authorization, authorization) }
        val body = response.bodyAsText()
        withClue("$path: $body") {
            response.status shouldBe HttpStatusCode.OK
            body shouldNotContain "likeCount"
        }
        return Json.parseToJsonElement(body).jsonObject
    }

    /** The posts with this id on a list page: more than one means that a like multiplied the row. */
    fun JsonObject.all(post: UUID): List<JsonObject> =
        getValue("posts").jsonArray.map { it.jsonObject }.filter { it.getValue("id").jsonPrimitive.content == post.toString() }

    /** `like_count` as sent on each wire: the raw JSON text, or null when the key is missing. */
    suspend fun ApplicationTestBuilder.counts(
        reader: UUID,
        post: UUID,
        lists: List<String>,
        reply: UUID? = null,
    ): Map<String, String?> =
        lists.associateWith { read(it, bearer(reader)).all(post).single()["like_count"]?.toString() } +
            listOfNotNull("/api/v1/posts/$post", reply?.let { "/api/v1/replies/$it/post" })
                .associateWith { read(it, bearer(reader))["like_count"]?.toString() } +
            ("endpoint" to read("/api/v1/posts/$post/likes/count", bearer(reader))["count"]?.toString())

    suspend fun ApplicationTestBuilder.guestCount(post: UUID): String? = read(GUEST, guest()).all(post).single()["like_count"]?.toString()

    fun profile(user: UUID) = "/api/v1/users/$user/posts"

    afterTest {
        seededUsers.forEach { execute("DELETE FROM post_replies WHERE author_id = ?", it) }
        seededUsers.forEach { PostEditsTestSupport.deletePostsByAuthor(dataSource, it) }
        seededUsers.forEach { PostEditsTestSupport.deleteUser(dataSource, it) }
        seededUsers.clear()
    }

    "every wire agrees with the endpoint: shadow-banned and deleted likers do not count" {
        val author = seedUser()
        val reader = seedUser()
        val post = seedPost(author)
        val deleted = seedUser()
        // The reader is one of the three visible likers, so that the post is on their liked list.
        listOf(reader, seedUser(), seedUser(), seedUser(shadowBanned = true), deleted).forEach { like(it, post) }
        execute("UPDATE users SET deleted_at = NOW() WHERE id = ?", deleted)
        // A like on another post, so that a count that is not tied to the post fails too.
        like(reader, seedPost(author))
        follow(reader, author)
        val reply = seedReply(post, author)
        withApp {
            val counts = counts(reader, post, listOf(NEARBY, FOLLOWING, GLOBAL, profile(author), LIKED), reply)
            counts shouldBe counts.mapValues { "3" }
            val own = counts(author, post, listOf(NEARBY, GLOBAL, profile(author)))
            own shouldBe own.mapValues { "3" }
            guestCount(post) shouldBe "3"
        }
    }

    "blocks between the reader and the likers change nothing, in either direction" {
        val author = seedUser()
        val blocking = seedUser()
        val plain = seedUser()
        val post = seedPost(author)
        val (first, second, third) = List(3) { seedUser() }
        listOf(first, second, third).forEach { like(it, post) }
        block(blocking, first)
        block(second, blocking)
        val reply = seedReply(post, author)
        listOf(blocking, plain).forEach { follow(it, author) }
        val own = seedPost(blocking)
        listOf(first, second).forEach { like(it, own) }
        withApp {
            val lists = listOf(NEARBY, FOLLOWING, GLOBAL, profile(author))
            val expected = counts(plain, post, lists, reply)
            expected shouldBe expected.mapValues { "3" }
            counts(blocking, post, lists, reply) shouldBe expected
            counts(blocking, own, listOf(profile(blocking))).values.toSet() shouldBe setOf("2")

            // The liked list needs the reader's own like, so both readers like the post, one after the other.
            like(blocking, post)
            counts(blocking, post, listOf(LIKED)).values.toSet() shouldBe setOf("4")
            execute("DELETE FROM post_likes WHERE post_id = ? AND user_id = ?", post, blocking)
            like(plain, post)
            counts(plain, post, listOf(LIKED)).values.toSet() shouldBe setOf("4")
        }
    }

    "a post without likes sends zero" {
        val author = seedUser()
        val reader = seedUser()
        val post = seedPost(author)
        follow(reader, author)
        val reply = seedReply(post, author)
        withApp {
            val counts = counts(reader, post, listOf(NEARBY, FOLLOWING, GLOBAL, profile(author)), reply)
            counts shouldBe counts.mapValues { "0" }
            counts(author, post, listOf(profile(author))).values.toSet() shouldBe setOf("0")
            guestCount(post) shouldBe "0"
            // Zero on the liked list: the one liker is shadow-banned.
            val banned = seedUser(shadowBanned = true)
            like(banned, post)
            counts(banned, post, listOf(LIKED)).values.toSet() shouldBe setOf("0")
        }
    }

    "the reader's own like counts, and leaves the number when it is taken back" {
        val author = seedUser()
        val reader = seedUser()
        val post = seedPost(author)
        like(seedUser(), post)
        follow(reader, author)
        withApp {
            val path = "/api/v1/posts/$post/like"
            val lists = listOf(NEARBY, FOLLOWING, GLOBAL, profile(author))

            suspend fun likedByReader() = lists.map { read(it, bearer(reader)).all(post).single()["liked_by_viewer"].toString() }.toSet()

            client.post(path) { header(HttpHeaders.Authorization, bearer(reader)) }.status shouldBe HttpStatusCode.NoContent
            counts(reader, post, lists + LIKED).values.toSet() shouldBe setOf("2")
            likedByReader() shouldBe setOf("true")

            client.delete(path) { header(HttpHeaders.Authorization, bearer(reader)) }.status shouldBe HttpStatusCode.NoContent
            counts(reader, post, lists).values.toSet() shouldBe setOf("1")
            likedByReader() shouldBe setOf("false")
        }
    }

    "a shadow-banned author reads their own post, and nobody else gets it" {
        val author = seedUser(shadowBanned = true)
        val reader = seedUser()
        val post = seedPost(author)
        like(author, post)
        like(reader, post)
        follow(reader, author)
        withApp {
            val lists = listOf(NEARBY, GLOBAL, profile(author), LIKED)
            val counts = counts(author, post, lists)
            counts shouldBe counts.mapValues { "1" }
            lists.forEach { withClue(it) { read(it, bearer(author)).all(post).single()["liked_by_viewer"].toString() shouldBe "true" } }
            read("/api/v1/posts/$post", bearer(author))["liked_by_viewer"].toString() shouldBe "true"

            listOf(NEARBY, FOLLOWING, GLOBAL, LIKED).forEach { withClue(it) { read(it, bearer(reader)).all(post) shouldBe emptyList() } }
            read(GUEST, guest()).all(post) shouldBe emptyList()
            client.get("/api/v1/posts/$post") { header(HttpHeaders.Authorization, bearer(reader)) }.status shouldBe HttpStatusCode.NotFound
        }
    }

    "likes do not multiply rows: each post once, with its own number" {
        val author = seedUser()
        val reader = seedUser()
        val likers = List(5) { seedUser() }
        val expected = listOf(0, 1, 3, 5).associateBy { seedPost(author) }
        expected.forEach { (post, n) -> likers.take(n).forEach { like(it, post) } }
        follow(reader, author)
        withApp {
            val pages = listOf(NEARBY, FOLLOWING, GLOBAL, profile(author)).map { it to bearer(reader) } + (GUEST to guest())
            pages.forEach { (path, token) ->
                val page = read(path, token)
                withClue(path) {
                    expected.mapValues { (post, _) -> page.all(post).map { it["like_count"].toString().toInt() } } shouldBe
                        expected.mapValues { (_, n) -> listOf(n) }
                }
            }
        }
    }
})
