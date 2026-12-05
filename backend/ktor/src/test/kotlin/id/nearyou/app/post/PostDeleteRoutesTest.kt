package id.nearyou.app.post

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.reportqueue.ReportQueueQuery
import id.nearyou.app.admin.reportqueue.ReportQueueRepository
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.engagement.LikeService
import id.nearyou.app.engagement.REPLY_CONTENT_KEY
import id.nearyou.app.engagement.ReplyService
import id.nearyou.app.engagement.likeRoutes
import id.nearyou.app.engagement.replyRoutes
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.image.ImageDeliveryUrls
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.repo.JdbcModerationQueueRepository
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcPostLikeRepository
import id.nearyou.app.infra.repo.JdbcPostReplyRepository
import id.nearyou.app.infra.repo.JdbcPostRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcSinglePostRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.infra.repo.PostEditHistoryQuery
import id.nearyou.app.moderation.ModerationList
import id.nearyou.app.moderation.ModerationListLoader
import id.nearyou.app.moderation.TextModerator
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.NearbyTimelineService
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.globalTimelineRoutes
import id.nearyou.app.timeline.timelineRoutes
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Date
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientCN

private fun hikari(): HikariDataSource {
    val url = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
    val user = System.getenv("DB_USER") ?: "postgres"
    val password = System.getenv("DB_PASSWORD") ?: "postgres"
    val config =
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            // Frugal pool + autoClose (CI connection-budget rule).
            maximumPoolSize = 2
            minimumIdle = 0
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

private const val POST_NOT_FOUND_BODY = """{"error":{"code":"post_not_found"}}"""

/**
 * `post-deletion`: `DELETE /api/v1/posts/{post_id}` (author self soft-delete) and its
 * effect on every user-facing read/write path, exercised through the real endpoint.
 * Posts sit at deep-Indian-Ocean coords (no kabupaten polygon, outside every other
 * timeline test's Nearby radius) so Nearby assertions see only this spec's rows.
 */
@Tags("database")
class PostDeleteRoutesTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-post-delete")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val deleteService = PostDeleteService(dataSource, JdbcPostRepository())
    val readService = PostReadService(JdbcSinglePostRepository(dataSource))
    val timelineLimiter = TimelineReadRateLimiter(InMemoryRateLimiter())
    val notificationEmitter = DbNotificationEmitter(JdbcNotificationRepository(dataSource))
    val likeService =
        LikeService(
            dataSource = dataSource,
            likes = JdbcPostLikeRepository(dataSource),
            notifications = notificationEmitter,
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = NoOpRateLimiter(),
            remoteConfig = StubRemoteConfig(),
        )
    val allowAll =
        object : ModerationListLoader {
            override fun load(list: ModerationList): List<String> = emptyList()

            override fun loadThreshold(): Int = 3
        }
    val replyService =
        ReplyService(
            dataSource = dataSource,
            replies = JdbcPostReplyRepository(dataSource),
            notifications = notificationEmitter,
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = NoOpRateLimiter(),
            remoteConfig = StubRemoteConfig(),
            textModerator = TextModerator(allowAll),
            moderationQueue = JdbcModerationQueueRepository(),
        )
    // Mounted only for GET /api/v1/posts/{id}/edits (the self-deleted post's history read).
    val editService =
        PostEditService(
            dataSource = dataSource,
            posts = JdbcPostRepository(),
            contentGuard = ContentLengthGuard(mapOf("post.content" to 280)),
            textModerator = TextModerator(allowAll),
            moderationQueue = JdbcModerationQueueRepository(),
            rateLimiter = PostEditRateLimiter(InMemoryRateLimiter()),
            remoteConfig = StubRemoteConfig(),
        )
    val lat = -10.5
    val lng = 105.0

    data class Seeded(val id: UUID, val token: String)

    fun seedUser(
        shadowBanned: Boolean = false,
        banned: Boolean = false,
    ): Seeded {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned, is_banned)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "pd_$short")
                ps.setString(3, "Post Delete Tester")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "d${short.take(7)}")
                ps.setBoolean(6, shadowBanned)
                ps.setBoolean(7, banned)
                ps.executeUpdate()
            }
        }
        return Seeded(id, jwtIssuer.issueAccessToken(id, tokenVersion = 0))
    }

    fun seedPost(
        authorId: UUID,
        content: String = "akan dihapus",
        autoHidden: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden)
                VALUES (?, ?, ?,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, authorId)
                ps.setString(3, content)
                ps.setDouble(4, lng)
                ps.setDouble(5, lat)
                ps.setDouble(6, lng)
                ps.setDouble(7, lat)
                ps.setBoolean(8, autoHidden)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun deletedAt(postId: UUID): Instant? =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT deleted_at FROM posts WHERE id = ?").use { ps ->
                ps.setObject(1, postId)
                ps.executeQuery().use { rs ->
                    check(rs.next()) { "post $postId missing" }
                    rs.getTimestamp("deleted_at")?.toInstant()
                }
            }
        }

    // Every column but deleted_at, as one JSON document (locations, city, image, tsv, timestamps).
    fun rowSansDeletedAt(postId: UUID): String =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT (to_jsonb(p) - 'deleted_at')::text FROM posts p WHERE id = ?").use { ps ->
                ps.setObject(1, postId)
                ps.executeQuery().use { rs ->
                    check(rs.next()) { "post $postId missing" }
                    rs.getString(1)
                }
            }
        }

    fun auditRowCount(): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM admin_actions_log").use { ps ->
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    fun seedReport(
        reporterId: UUID,
        postId: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO reports (id, reporter_id, target_type, target_id, reason_category) VALUES (?, ?, 'post', ?, 'spam')",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, reporterId)
                ps.setObject(3, postId)
                ps.executeUpdate()
            }
        }
        return id
    }

    // posts/replies/likes/reports FK to users — delete children first.
    fun cleanup(vararg ids: UUID) {
        dataSource.connection.use { conn ->
            ids.forEach { id ->
                listOf(
                    "DELETE FROM reports WHERE reporter_id = ?",
                    "DELETE FROM moderation_queue WHERE target_id IN (SELECT id FROM posts WHERE author_id = ?)",
                    "DELETE FROM notifications WHERE user_id = ? OR actor_user_id = ?",
                    "DELETE FROM post_likes WHERE user_id = ?",
                    "DELETE FROM post_replies WHERE author_id = ?",
                    "DELETE FROM posts WHERE author_id = ?",
                    "DELETE FROM users WHERE id = ?",
                ).forEach { sql ->
                    conn.prepareStatement(sql).use { ps ->
                        repeat(sql.count { it == '?' }) { i -> ps.setObject(i + 1, id) }
                        ps.executeUpdate()
                    }
                }
            }
        }
    }

    suspend fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application {
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                        },
                    )
                }
                install(Authentication) { configureUserJwt(keys, users, Instant::now) }
                postDeleteRoutes(deleteService)
                singlePostRoutes(readService)
                globalTimelineRoutes(
                    GlobalTimelineService(JdbcPostsGlobalRepository(dataSource)),
                    timelineLimiter,
                    ImageDeliveryUrls { null },
                )
                timelineRoutes(NearbyTimelineService(JdbcPostsTimelineRepository(dataSource)), timelineLimiter, ImageDeliveryUrls { null })
                likeRoutes(likeService)
                replyRoutes(replyService, ContentLengthGuard(mapOf(REPLY_CONTENT_KEY to 280)))
                postEditRoutes(editService, PostEditHistoryQuery(dataSource))
            }
            block()
        }
    }

    suspend fun ApplicationTestBuilder.deletePost(
        postId: String,
        token: String?,
    ): HttpResponse =
        createClient { install(ClientCN) { json() } }.delete("/api/v1/posts/$postId") {
            if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        }

    suspend fun ApplicationTestBuilder.getPost(
        postId: UUID,
        token: String,
    ): HttpResponse =
        createClient { install(ClientCN) { json() } }.get("/api/v1/posts/$postId") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }

    suspend fun ApplicationTestBuilder.timelineIds(
        path: String,
        token: String,
    ): List<String> {
        val resp =
            createClient { install(ClientCN) { json() } }.get(path) {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        resp.status shouldBe HttpStatusCode.OK
        return Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }
    }

    val globalPath = "/api/v1/timeline/global"
    val nearbyPath = "/api/v1/timeline/nearby?lat=$lat&lng=$lng&radius_m=${NearbyTimelineService.FREE_RADIUS_M}"

    // ---------- Author self-delete endpoint ----------

    "own live post → 204 empty body; deleted_at set; every other column unchanged" {
        val a = seedUser()
        try {
            val p = seedPost(a.id, content = "isi asli")
            val before = rowSansDeletedAt(p)
            withApp {
                val resp = deletePost(p.toString(), a.token)
                resp.status shouldBe HttpStatusCode.NoContent
                resp.bodyAsText() shouldBe ""
            }
            deletedAt(p).shouldNotBeNull()
            rowSansDeletedAt(p) shouldBe before
        } finally {
            cleanup(a.id)
        }
    }

    "another user's post → 204 and the row is untouched" {
        val a = seedUser()
        val b = seedUser()
        try {
            val q = seedPost(b.id)
            withApp { deletePost(q.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            deletedAt(q).shouldBeNull()
        } finally {
            cleanup(a.id, b.id)
        }
    }

    "repeat delete → 204 and the first deleted_at is kept" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            withApp {
                deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent
                val t1 = deletedAt(p).shouldNotBeNull()
                deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent
                deletedAt(p) shouldBe t1
            }
        } finally {
            cleanup(a.id)
        }
    }

    "non-existent post id → 204" {
        val a = seedUser()
        try {
            withApp { deletePost(UUID.randomUUID().toString(), a.token).status shouldBe HttpStatusCode.NoContent }
        } finally {
            cleanup(a.id)
        }
    }

    "malformed post id → 400 invalid_request, no row modified" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            withApp {
                val resp = deletePost("not-a-uuid", a.token)
                resp.status shouldBe HttpStatusCode.BadRequest
                Json.parseToJsonElement(resp.bodyAsText()).jsonObject["error"]!!.jsonObject["code"]!!
                    .jsonPrimitive.content shouldBe "invalid_request"
            }
            deletedAt(p).shouldBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "unauthenticated → 401 and the post is unchanged" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            withApp { deletePost(p.toString(), token = null).status shouldBe HttpStatusCode.Unauthorized }
            deletedAt(p).shouldBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "a shadow-banned author can delete their own post" {
        val a = seedUser(shadowBanned = true)
        try {
            val p = seedPost(a.id)
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            deletedAt(p).shouldNotBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "a banned caller is rejected with 403 at the auth boundary and nothing is written" {
        val a = seedUser(banned = true)
        try {
            val p = seedPost(a.id)
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.Forbidden }
            deletedAt(p).shouldBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "a suspended caller is rejected with 403 at the auth boundary and nothing is written" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            dataSource.connection.use { conn ->
                conn.prepareStatement("UPDATE users SET suspended_until = NOW() + INTERVAL '7 days' WHERE id = ?").use { ps ->
                    ps.setObject(1, a.id)
                    ps.executeUpdate()
                }
            }
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.Forbidden }
            deletedAt(p).shouldBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "the author's own auto-hidden post → 204 and deleted_at set" {
        val a = seedUser()
        try {
            val p = seedPost(a.id, autoHidden = true)
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            deletedAt(p).shouldNotBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    // ---------- Not rate-limited, no audit ----------

    "30 deletes in a row are never throttled" {
        val a = seedUser()
        try {
            val ids = List(30) { seedPost(a.id) }
            withApp {
                ids.forEach { deletePost(it.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            }
            ids.forEach { deletedAt(it).shouldNotBeNull() }
        } finally {
            cleanup(a.id)
        }
    }

    "a self-delete writes no admin_actions_log row" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            val before = auditRowCount()
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            auditRowCount() shouldBe before
        } finally {
            cleanup(a.id)
        }
    }

    // ---------- Gone from every user-facing read and write path ----------

    "the author can no longer read, timeline, like, or reply to their deleted post" {
        val a = seedUser()
        try {
            val p = seedPost(a.id)
            PostEditHistoryQuery(dataSource).history(p, a.id) shouldBe emptyList() // precondition: resolves while live
            withApp {
                // Precondition: live post visible to its author on both feeds.
                timelineIds(globalPath, a.token).contains(p.toString()) shouldBe true
                timelineIds(nearbyPath, a.token).contains(p.toString()) shouldBe true

                deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent

                val read = getPost(p, a.token)
                read.status shouldBe HttpStatusCode.NotFound
                read.bodyAsText() shouldBe POST_NOT_FOUND_BODY
                timelineIds(globalPath, a.token).contains(p.toString()) shouldBe false
                timelineIds(nearbyPath, a.token).contains(p.toString()) shouldBe false

                val client = createClient { install(ClientCN) { json() } }
                val like = client.post("/api/v1/posts/$p/like") { header(HttpHeaders.Authorization, "Bearer ${a.token}") }
                like.status shouldBe HttpStatusCode.NotFound
                like.bodyAsText() shouldBe POST_NOT_FOUND_BODY
                val reply =
                    client.post("/api/v1/posts/$p/replies") {
                        header(HttpHeaders.Authorization, "Bearer ${a.token}")
                        contentType(ContentType.Application.Json)
                        setBody("""{"content":"masih bisa?"}""")
                    }
                reply.status shouldBe HttpStatusCode.NotFound
                reply.bodyAsText() shouldBe POST_NOT_FOUND_BODY

                listOf("/api/v1/posts/$p/replies", "/api/v1/posts/$p/likes/count", "/api/v1/posts/$p/edits").forEach { path ->
                    val read = client.get(path) { header(HttpHeaders.Authorization, "Bearer ${a.token}") }
                    read.status shouldBe HttpStatusCode.NotFound
                    read.bodyAsText() shouldBe POST_NOT_FOUND_BODY
                }
            }
            // The edit-history query behind GET /api/v1/posts/{id}/edits resolves nothing (the route's 404 above).
            PostEditHistoryQuery(dataSource).history(p, a.id).shouldBeNull()
        } finally {
            cleanup(a.id)
        }
    }

    "a deleted post is gone for other viewers too" {
        val a = seedUser()
        val b = seedUser()
        try {
            val p = seedPost(a.id)
            withApp {
                getPost(p, b.token).status shouldBe HttpStatusCode.OK // precondition
                timelineIds(globalPath, b.token).contains(p.toString()) shouldBe true // precondition
                deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent

                timelineIds(globalPath, b.token).contains(p.toString()) shouldBe false
                val read = getPost(p, b.token)
                read.status shouldBe HttpStatusCode.NotFound
                read.bodyAsText() shouldBe POST_NOT_FOUND_BODY
            }
        } finally {
            cleanup(a.id, b.id)
        }
    }

    // ---------- Moderation evidence survives ----------

    "a reported post deleted by its author stays in the admin report queue, action user = author" {
        val a = seedUser()
        val b = seedUser()
        try {
            val p = seedPost(a.id)
            val since = Instant.now().minusSeconds(5)
            val report = seedReport(b.id, p)
            withApp { deletePost(p.toString(), a.token).status shouldBe HttpStatusCode.NoContent }
            deletedAt(p) shouldNotBe null

            val row =
                ReportQueueRepository(dataSource)
                    .query(ReportQueueQuery(targetType = "post", fromInclusive = since))
                    .rows
                    .single { it.id == report }
            row.targetId shouldBe p
            row.actionUserId shouldBe a.id
        } finally {
            cleanup(a.id, b.id)
        }
    }
})
