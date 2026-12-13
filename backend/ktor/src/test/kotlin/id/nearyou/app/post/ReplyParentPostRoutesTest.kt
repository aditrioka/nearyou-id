package id.nearyou.app.post

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.infra.repo.JdbcSinglePostRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Date
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private fun hikari(): HikariDataSource {
    val url = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
    val user = System.getenv("DB_USER") ?: "postgres"
    val password = System.getenv("DB_PASSWORD") ?: "postgres"
    val config =
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            // Frugal pool + autoClose (CI connection-budget rule); cleanup runs per test in `finally`,
            // before the spec-end close.
            maximumPoolSize = 2
            minimumIdle = 0
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

/** The single-post-read constant 404 body. Every miss on the reply route MUST be byte-identical to it. */
private const val POST_NOT_FOUND_BODY = """{"error":{"code":"post_not_found"}}"""

/**
 * `GET /api/v1/replies/{reply_id}/post` (single-post-read delta, `notification-reply-and-redaction-deep-link`):
 * the reply gate (soft-delete, shadow-ban + auto-hide own-reply bypass, bidirectional block on the reply
 * author) then the unchanged parent read. Posts are seeded at deep-ocean coords so no Nearby suite sees them;
 * every test deletes its rows in `finally` so the location-agnostic Global suite stays clean.
 */
@Tags("database")
class ReplyParentPostRoutesTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-reply-parent")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val service = PostReadService(JdbcSinglePostRepository(dataSource))

    data class SeededUser(val id: UUID, val token: String)

    fun seedUser(shadowBanned: Boolean = false): SeededUser {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "rp_$short")
                ps.setString(3, "Reply Parent Tester")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "r${short.take(7)}")
                ps.setBoolean(6, shadowBanned)
                ps.executeUpdate()
            }
        }
        return SeededUser(id, jwtIssuer.issueAccessToken(id, tokenVersion = 0))
    }

    fun seedPost(
        authorId: UUID,
        autoHidden: Boolean = false,
        softDeleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden, deleted_at)
                VALUES (?, ?, 'induk',
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, authorId)
                ps.setBoolean(3, autoHidden)
                if (softDeleted) ps.setTimestamp(4, Timestamp.from(Instant.now())) else ps.setNull(4, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun seedReply(
        postId: UUID,
        authorId: UUID,
        autoHidden: Boolean = false,
        softDeleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO post_replies (id, post_id, author_id, content, is_auto_hidden, deleted_at) VALUES (?, ?, ?, 'balas', ?, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, postId)
                ps.setObject(3, authorId)
                ps.setBoolean(4, autoHidden)
                if (softDeleted) ps.setTimestamp(5, Timestamp.from(Instant.now())) else ps.setNull(5, Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun insertBlock(
        blocker: UUID,
        blocked: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?) ON CONFLICT DO NOTHING").use {
                it.setObject(1, blocker)
                it.setObject(2, blocked)
                it.executeUpdate()
            }
        }
    }

    fun cleanup(vararg ids: UUID) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                ids.forEach {
                    st.executeUpdate("DELETE FROM user_blocks WHERE blocker_id = '$it' OR blocked_id = '$it'")
                    st.executeUpdate("DELETE FROM post_replies WHERE author_id = '$it'")
                    st.executeUpdate("DELETE FROM post_replies WHERE post_id IN (SELECT id FROM posts WHERE author_id = '$it')")
                    st.executeUpdate("DELETE FROM posts WHERE author_id = '$it'")
                    st.executeUpdate("DELETE FROM users WHERE id = '$it'")
                }
            }
        }
    }

    suspend fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application {
                install(ContentNegotiation) { json(Json { explicitNulls = false }) }
                install(Authentication) { configureUserJwt(keys, users, Instant::now) }
                singlePostRoutes(service)
            }
            block()
        }
    }

    suspend fun ApplicationTestBuilder.getParent(
        replyId: String,
        token: String?,
    ): Pair<HttpStatusCode, String> {
        val resp =
            client.get("/api/v1/replies/$replyId/post") {
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
            }
        return resp.status to resp.bodyAsText()
    }

    fun String.obj(): JsonObject = Json.parseToJsonElement(this).jsonObject

    suspend fun ApplicationTestBuilder.assertHidden(
        replyId: UUID,
        token: String,
    ) {
        val (status, body) = getParent(replyId.toString(), token)
        status shouldBe HttpStatusCode.NotFound
        body shouldBe POST_NOT_FOUND_BODY
    }

    "a visible reply resolves to its parent post with no coordinate key" {
        val postAuthor = seedUser()
        val replier = seedUser()
        val viewer = seedUser()
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id)
            withApp {
                val (status, body) = getParent(reply.toString(), viewer.token)
                status shouldBe HttpStatusCode.OK
                val o = body.obj()
                o["id"]!!.jsonPrimitive.content shouldBe post.toString()
                o["content"]!!.jsonPrimitive.content shouldBe "induk"
                // The PARENT post's author, not the replier's (the wire's mixed-case author keys).
                o["authorUsername"]!!.jsonPrimitive.content shouldBe "rp_${postAuthor.id.toString().replace("-", "").take(8)}"
                o["authorDisplayName"]!!.jsonPrimitive.content shouldBe "Reply Parent Tester"
                o.containsKey("city_name") shouldBe true
                o.containsKey("liked_by_viewer") shouldBe true
                o.containsKey("reply_count") shouldBe true
                listOf("latitude", "longitude", "display_location", "actual_location").forEach { o.containsKey(it) shouldBe false }
            }
        } finally {
            cleanup(viewer.id, replier.id, postAuthor.id)
        }
    }

    "the reply-parent read carries the viewer's followedByViewer for the PARENT post's author" {
        val postAuthor = seedUser()
        val replier = seedUser()
        val viewer = seedUser()
        // The viewer follows the parent post's author, not the replier: the flag is about the parent author.
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)").use { ps ->
                ps.setObject(1, viewer.id)
                ps.setObject(2, postAuthor.id)
                ps.executeUpdate()
            }
        }
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id)
            withApp {
                val (status, body) = getParent(reply.toString(), viewer.token)
                status shouldBe HttpStatusCode.OK
                body.obj()["followedByViewer"]!!.jsonPrimitive.boolean shouldBe true
            }
        } finally {
            cleanup(viewer.id, replier.id, postAuthor.id)
        }
    }

    "the author of an auto-hidden reply resolves its parent; another viewer gets the constant 404" {
        val postAuthor = seedUser()
        val replier = seedUser()
        val viewer = seedUser()
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id, autoHidden = true)
            withApp {
                val (status, body) = getParent(reply.toString(), replier.token)
                status shouldBe HttpStatusCode.OK
                body.obj()["id"]!!.jsonPrimitive.content shouldBe post.toString()
                assertHidden(reply, viewer.token)
            }
        } finally {
            cleanup(viewer.id, replier.id, postAuthor.id)
        }
    }

    "a soft-deleted reply is unresolvable, including for its own author" {
        val postAuthor = seedUser()
        val replier = seedUser()
        val viewer = seedUser()
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id, softDeleted = true)
            withApp {
                assertHidden(reply, viewer.token)
                assertHidden(reply, replier.token)
            }
        } finally {
            cleanup(viewer.id, replier.id, postAuthor.id)
        }
    }

    "a shadow-banned reply author is hidden from others but resolves for themself" {
        val postAuthor = seedUser()
        val replier = seedUser(shadowBanned = true)
        val viewer = seedUser()
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id)
            withApp {
                assertHidden(reply, viewer.token)
                val (status, body) = getParent(reply.toString(), replier.token)
                status shouldBe HttpStatusCode.OK
                body.obj()["id"]!!.jsonPrimitive.content shouldBe post.toString()
            }
        } finally {
            cleanup(viewer.id, replier.id, postAuthor.id)
        }
    }

    "a block in either direction with the reply author hides the reply" {
        val postAuthor = seedUser()
        val replier = seedUser()
        val blocker = seedUser()
        val blockedBy = seedUser()
        try {
            val post = seedPost(postAuthor.id)
            val reply = seedReply(post, replier.id)
            insertBlock(blocker = blocker.id, blocked = replier.id)
            insertBlock(blocker = replier.id, blocked = blockedBy.id)
            withApp {
                assertHidden(reply, blocker.token)
                assertHidden(reply, blockedBy.token)
            }
        } finally {
            cleanup(blocker.id, blockedBy.id, replier.id, postAuthor.id)
        }
    }

    "an unresolvable parent collapses to the same constant 404" {
        val postAuthor = seedUser()
        val bannedAuthor = seedUser(shadowBanned = true)
        val replier = seedUser()
        val viewer = seedUser()
        try {
            val deletedReply = seedReply(seedPost(postAuthor.id, softDeleted = true), replier.id)
            val hiddenReply = seedReply(seedPost(postAuthor.id, autoHidden = true), replier.id)
            val bannedReply = seedReply(seedPost(bannedAuthor.id), replier.id)
            // The parent author blocks in EITHER direction: the author blocked the viewer, or the viewer
            // blocked the author.
            val blockedAuthor = seedUser()
            val blockedReply = seedReply(seedPost(blockedAuthor.id), replier.id)
            insertBlock(blocker = blockedAuthor.id, blocked = viewer.id)
            val blockingAuthor = seedUser()
            val blockingReply = seedReply(seedPost(blockingAuthor.id), replier.id)
            insertBlock(blocker = viewer.id, blocked = blockingAuthor.id)
            try {
                withApp {
                    listOf(deletedReply, hiddenReply, bannedReply, blockedReply, blockingReply)
                        .forEach { assertHidden(it, viewer.token) }
                }
            } finally {
                cleanup(blockedAuthor.id, blockingAuthor.id)
            }
        } finally {
            cleanup(viewer.id, replier.id, bannedAuthor.id, postAuthor.id)
        }
    }

    "unknown reply, malformed id, and unauthenticated calls" {
        val viewer = seedUser()
        try {
            withApp {
                assertHidden(UUID.randomUUID(), viewer.token)
                val (badStatus, badBody) = getParent("not-a-uuid", viewer.token)
                badStatus shouldBe HttpStatusCode.BadRequest
                badBody.obj()["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe "invalid_request"
                getParent(UUID.randomUUID().toString(), token = null).first shouldBe HttpStatusCode.Unauthorized
            }
        } finally {
            cleanup(viewer.id)
        }
    }
})
