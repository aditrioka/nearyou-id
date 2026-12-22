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
import id.nearyou.app.engagement.ReplyService
import id.nearyou.app.engagement.replyRoutes
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.guest.GuestTimelineService
import id.nearyou.app.guest.guestTimelineRoutes
import id.nearyou.app.image.imageDeliveryUrls
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.repo.JdbcModerationQueueRepository
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcPostReplyRepository
import id.nearyou.app.infra.repo.JdbcPostsFollowingRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsGuestRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcProfilePostsRepository
import id.nearyou.app.infra.repo.JdbcSearchRepository
import id.nearyou.app.infra.repo.JdbcSinglePostRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.moderation.ModerationList
import id.nearyou.app.moderation.ModerationListLoader
import id.nearyou.app.moderation.TextModerator
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.search.SearchRateLimiter
import id.nearyou.app.search.SearchService
import id.nearyou.app.search.searchRoutes
import id.nearyou.app.subscription.SubscriptionEventRepository
import id.nearyou.app.subscription.SubscriptionService
import id.nearyou.app.timeline.FollowingTimelineService
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.NearbyTimelineService
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.followingTimelineRoutes
import id.nearyou.app.timeline.globalTimelineRoutes
import id.nearyou.app.timeline.timelineRoutes
import id.nearyou.app.user.JdbcUserProfileReader
import id.nearyou.app.user.ProfilePostsService
import id.nearyou.app.user.UserProfileService
import id.nearyou.app.user.profilePostsRoutes
import id.nearyou.app.user.userProfileRoutes
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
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

private const val CAMEL = "authorIsPremium"
private const val SNAKE = "author_is_premium"

/**
 * `content-author-premium`: every wire that returns a content author says whether that author shows the Premium
 * badge, with the same answer the author's own profile gives.
 *
 * Posts are dated tomorrow so they top the shared test database.
 */
@Tags("database")
class ContentAuthorPremiumTest : StringSpec({
    val dataSource = autoClose(TestDb.runtimePool())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-content-author-premium")
    val issuer = JwtIssuer(keys)
    val notifications = DbNotificationEmitter(JdbcNotificationRepository(dataSource))
    val subscriptions =
        SubscriptionService(
            dataSource = dataSource,
            repository = SubscriptionEventRepository(),
            notifications = notifications,
            dispatcher = NoopNotificationDispatcher(),
        )
    val replies =
        ReplyService(
            dataSource = dataSource,
            replies = JdbcPostReplyRepository(dataSource),
            notifications = notifications,
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = NoOpRateLimiter(),
            remoteConfig = StubRemoteConfig(),
            textModerator =
                TextModerator(
                    object : ModerationListLoader {
                        override fun load(list: ModerationList): List<String> = emptyList()

                        override fun loadThreshold(): Int = 3
                    },
                ),
            moderationQueue = JdbcModerationQueueRepository(),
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

    fun seedUser(
        subscription: String,
        shadowBanned: Boolean = false,
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource, shadowBanned = shadowBanned)
        seededUsers += id
        execute("UPDATE users SET subscription_status = ? WHERE id = ?", subscription, id)
        return id
    }

    fun seedPost(
        author: UUID,
        content: String = "halo",
    ): UUID = PostEditsTestSupport.seedPost(dataSource, author, content = content, createdAt = tomorrow)

    fun like(
        viewer: UUID,
        post: UUID,
    ) = execute("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)", post, viewer)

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
                replyRoutes(replies, ContentLengthGuard(mapOf("reply.content" to 280)))
                searchRoutes(SearchService(JdbcSearchRepository(dataSource), SearchRateLimiter(NoOpRateLimiter()), StubRemoteConfig()))
                guestTimelineRoutes(GuestTimelineService(JdbcPostsGuestRepository(dataSource)), limiter)
                userProfileRoutes(UserProfileService(JdbcUserProfileReader(dataSource)))
            }
            block()
        }

    suspend fun ApplicationTestBuilder.read(
        path: String,
        authorization: String,
    ): JsonObject {
        val response = client.get(path) { header(HttpHeaders.Authorization, authorization) }
        val body = response.bodyAsText()
        withClue("$path: $body") {
            response.status shouldBe HttpStatusCode.OK
            // Only the boolean may leave the server, never the subscription state behind it.
            body shouldNotContain "premium_active"
            body shouldNotContain "subscription"
        }
        return Json.parseToJsonElement(body).jsonObject
    }

    suspend fun ApplicationTestBuilder.reply(
        post: UUID,
        authorization: String,
    ): JsonObject {
        val response =
            client.post("/api/v1/posts/$post/replies") {
                header(HttpHeaders.Authorization, authorization)
                contentType(ContentType.Application.Json)
                setBody("""{"content":"balasan baru"}""")
            }
        response.status shouldBe HttpStatusCode.Created
        val body = response.bodyAsText()
        body shouldNotContain "premium_active"
        body shouldNotContain "subscription"
        return Json.parseToJsonElement(body).jsonObject
    }

    fun bearer(user: UUID) = "Bearer ${issuer.issueAccessToken(user, tokenVersion = 0)}"

    /** The flag as sent: the raw JSON text, or null when the key is missing. */
    fun JsonObject.flag(
        list: String,
        idKey: String,
        id: UUID,
        key: String,
    ): String? =
        getValue(list).jsonArray.map { it.jsonObject }
            .single { it.getValue(idKey).jsonPrimitive.content == id.toString() }[key]?.toString()

    val nearby = "/api/v1/timeline/nearby?lat=${PostEditsTestSupport.LAT}&lng=${PostEditsTestSupport.LON}&radius_m=20000"

    afterTest {
        seededUsers.forEach {
            execute("DELETE FROM subscription_events WHERE user_id = ?", it)
            execute("DELETE FROM post_replies WHERE author_id = ?", it)
        }
        seededUsers.forEach { PostEditsTestSupport.deletePostsByAuthor(dataSource, it) }
        seededUsers.forEach { PostEditsTestSupport.deleteUser(dataSource, it) }
        seededUsers.clear()
    }

    "every read says whether the author shows the badge, and agrees with the profile" {
        // Search is Premium-only, so the viewer is Premium. Its own status must not leak into the authors' flags.
        val viewer = seedUser("premium_active")
        val word = "lencana${UUID.randomUUID().toString().take(8)}"
        val expired = seedUser("premium_active")
        subscriptions.process(
            SubscriptionService.IncomingEvent("EXPIRATION", "rc_${UUID.randomUUID()}", expired, null, null, null, null),
        ) shouldBe SubscriptionService.Result.Ok
        val authors =
            mapOf(
                "Premium" to (seedUser("premium_active") to true),
                "free" to (seedUser("free") to false),
                "expired" to (expired to false),
                "billing retry" to (seedUser("premium_billing_retry") to false),
            )
        val thread = seedPost(seedUser("free"))
        val posts = authors.mapValues { (_, author) -> seedPost(author.first, content = "$word halo") }
        val threadReplies = authors.mapValues { (_, author) -> seedReply(thread, author.first) }
        authors.values.forEach { (author, _) ->
            execute("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", viewer, author)
        }
        posts.values.forEach { like(viewer, it) }

        withApp {
            val token = bearer(viewer)
            val lists =
                mapOf(
                    "Nearby" to read(nearby, token),
                    "Following" to read("/api/v1/timeline/following", token),
                    "Global" to read("/api/v1/timeline/global", token),
                    "liked list" to read("/api/v1/user/liked-posts", token),
                    "guest feed" to read("/api/v1/guest/timeline/global", "Guest ${issuer.issueGuestToken()}"),
                )
            val search = read("/api/v1/search?q=$word", token)
            val replyList = read("/api/v1/posts/$thread/replies", token)

            authors.forEach { (state, author) ->
                val (id, premium) = author
                val post = posts.getValue(state)
                val flags =
                    lists.mapValues { (_, body) -> body.flag("posts", "id", post, CAMEL) } +
                        mapOf(
                            "author list" to read("/api/v1/users/$id/posts", token).flag("posts", "id", post, CAMEL),
                            "single post" to read("/api/v1/posts/$post", token)[CAMEL]?.toString(),
                            "reply's post" to read("/api/v1/replies/${seedReply(post, viewer)}/post", token)[CAMEL]?.toString(),
                            "search" to search.flag("results", "post_id", post, SNAKE),
                            "replies" to replyList.flag("replies", "id", threadReplies.getValue(state), SNAKE),
                            "profile" to read("/api/v1/users/$id", token)["isPremium"]?.toString(),
                        )
                withClue("$state author") { flags shouldBe flags.mapValues { premium.toString() } }
                replyList.flag("replies", "id", threadReplies.getValue(state), CAMEL) shouldBe null
            }
        }
    }

    // A shadow-banned viewer reads their own content through the self arms alone. A badge that went missing there
    // would tell them they are banned.
    "a viewer's own content follows the same rule, shadow-banned or not" {
        val thread = seedPost(seedUser("free"))
        listOf("premium_active" to true, "free" to false).forEach { (status, premium) ->
            listOf(false, true).forEach { shadowBanned ->
                val viewer = seedUser(status, shadowBanned = shadowBanned)
                val post = seedPost(viewer)
                like(viewer, post)
                withApp {
                    val token = bearer(viewer)
                    val newReply = reply(thread, token)
                    val flags =
                        mapOf(
                            "Nearby" to nearby,
                            "Global" to "/api/v1/timeline/global",
                            "own list" to "/api/v1/users/$viewer/posts",
                            "liked list" to "/api/v1/user/liked-posts",
                        ).mapValues { (_, path) -> read(path, token).flag("posts", "id", post, CAMEL) } +
                            mapOf(
                                "single post" to read("/api/v1/posts/$post", token)[CAMEL]?.toString(),
                                "new reply" to newReply[SNAKE]?.toString(),
                                "reply list" to
                                    read("/api/v1/posts/$thread/replies", token)
                                        .flag("replies", "id", UUID.fromString(newReply.getValue("id").jsonPrimitive.content), SNAKE),
                            )
                    withClue("$status, shadow-banned $shadowBanned") { flags shouldBe flags.mapValues { premium.toString() } }
                }
            }
        }
    }

    // The other wires do not return a deleted author at all.
    "a deleted author shows no badge even if Premium was active at the deletion" {
        val viewer = seedUser("free")
        val author = seedUser("premium_active")
        val post = seedPost(author)
        like(viewer, post)
        execute("UPDATE users SET deleted_at = NOW() WHERE id = ?", author)
        withApp {
            val token = bearer(viewer)
            val flags =
                mapOf(
                    "Nearby" to read(nearby, token).flag("posts", "id", post, CAMEL),
                    "Global" to read("/api/v1/timeline/global", token).flag("posts", "id", post, CAMEL),
                    "liked list" to read("/api/v1/user/liked-posts", token).flag("posts", "id", post, CAMEL),
                    "single post" to read("/api/v1/posts/$post", token)[CAMEL]?.toString(),
                )
            flags shouldBe flags.mapValues { "false" }
        }
    }
})
