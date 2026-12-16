package id.nearyou.app.user

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.image.imageDeliveryUrls
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcProfilePostsRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.NearbyTimelineService
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.globalTimelineRoutes
import id.nearyou.app.timeline.timelineRoutes
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.sql.Date
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientCN

private fun hikari(): HikariDataSource {
    val config =
        HikariConfig().apply {
            jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
            username = System.getenv("DB_USER") ?: "postgres"
            password = System.getenv("DB_PASSWORD") ?: "postgres"
            // Frugal pool + autoClose (CI connection-budget rule); every test cleans up in its own finally.
            maximumPoolSize = 2
            minimumIdle = 0
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

private const val NOT_FOUND = """{"error":{"code":"user_not_found"}}"""
private const val PRIVATE = """{"error":{"code":"profile_private"}}"""

/** Counts every limiter acquire, so a test can prove the profile lists never touch the timeline buckets. */
private class CountingRateLimiter(private val delegate: RateLimiter) : RateLimiter {
    val acquires = ConcurrentLinkedQueue<String>()

    override fun tryAcquire(
        userId: UUID,
        key: String,
        capacity: Int,
        ttl: Duration,
    ): RateLimiter.Outcome {
        acquires.add(key)
        return delegate.tryAcquire(userId, key, capacity, ttl)
    }

    override fun tryAcquireByKey(
        key: String,
        capacity: Int,
        ttl: Duration,
    ): RateLimiter.Outcome = delegate.tryAcquireByKey(key, capacity, ttl)

    override fun releaseMostRecent(
        userId: UUID,
        key: String,
    ) = delegate.releaseMostRecent(userId, key)
}

/**
 * `profile-post-lists`: `GET /api/v1/users/{user_id}/posts` + `GET /api/v1/user/liked-posts`. Posts are seeded at
 * deep-ocean coordinates with explicit MICROS-truncated timestamps; every test deletes its own rows in a
 * `finally` (likes → posts → users), since the Global timeline suites assert exact post sets.
 */
@Tags("database")
class ProfilePostsRoutesTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-profile-posts")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val repository = JdbcProfilePostsRepository(dataSource)
    val service = ProfilePostsService(repository)
    val t0 = Instant.parse("2026-03-01T08:00:00Z")

    data class U(val id: UUID, val token: String)

    fun seedUser(
        subscriptionStatus: String = "free",
        shadowBanned: Boolean = false,
        deleted: Boolean = false,
        privateOptIn: Boolean = false,
        privacyFlipAt: Instant? = null,
    ): U {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, subscription_status,
                                   is_shadow_banned, deleted_at, private_profile_opt_in, privacy_flip_scheduled_at)
                VALUES (?, ?, 'Profile Lists', ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "ppl_$short")
                ps.setDate(3, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(4, "l${short.take(7)}")
                ps.setString(5, subscriptionStatus)
                ps.setBoolean(6, shadowBanned)
                ps.setTimestamp(7, if (deleted) Timestamp.from(Instant.now()) else null)
                ps.setBoolean(8, privateOptIn)
                ps.setTimestamp(9, privacyFlipAt?.let(Timestamp::from))
                ps.executeUpdate()
            }
        }
        return U(id, jwtIssuer.issueAccessToken(id, tokenVersion = 0))
    }

    fun seedPost(
        author: UUID,
        createdAt: Instant,
        autoHidden: Boolean = false,
        deleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, city_name,
                                   is_auto_hidden, deleted_at, created_at)
                VALUES (?, ?, 'profile list post', ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                        ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography, 'Kota Uji', ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, author)
                ps.setBoolean(3, autoHidden)
                ps.setTimestamp(4, if (deleted) Timestamp.from(createdAt) else null)
                ps.setTimestamp(5, Timestamp.from(createdAt.truncatedTo(ChronoUnit.MICROS)))
                ps.executeUpdate()
            }
        }
        return id
    }

    fun like(
        user: UUID,
        post: UUID,
        at: Instant,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("INSERT INTO post_likes (post_id, user_id, created_at) VALUES (?, ?, ?)").use { ps ->
                ps.setObject(1, post)
                ps.setObject(2, user)
                ps.setTimestamp(3, Timestamp.from(at.truncatedTo(ChronoUnit.MICROS)))
                ps.executeUpdate()
            }
        }
    }

    fun exec(
        sql: String,
        a: UUID,
        b: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, a)
                ps.setObject(2, b)
                ps.executeUpdate()
            }
        }
    }

    fun follow(
        follower: UUID,
        followee: UUID,
    ) = exec("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, followee)

    fun blockUser(
        blocker: UUID,
        blocked: UUID,
    ) = exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", blocker, blocked)

    fun reply(
        author: UUID,
        post: UUID,
    ) = exec("INSERT INTO post_replies (post_id, author_id, content) VALUES (?, ?, 'a reply')", post, author)

    fun cleanup(vararg ids: U) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                ids.forEach {
                    st.executeUpdate("DELETE FROM post_replies WHERE author_id = '${it.id}'")
                    st.executeUpdate("DELETE FROM post_replies WHERE post_id IN (SELECT id FROM posts WHERE author_id = '${it.id}')")
                    st.executeUpdate("DELETE FROM post_likes WHERE user_id = '${it.id}'")
                    st.executeUpdate("DELETE FROM post_likes WHERE post_id IN (SELECT id FROM posts WHERE author_id = '${it.id}')")
                }
                ids.forEach {
                    st.executeUpdate("DELETE FROM follows WHERE follower_id = '${it.id}' OR followee_id = '${it.id}'")
                    st.executeUpdate("DELETE FROM user_blocks WHERE blocker_id = '${it.id}' OR blocked_id = '${it.id}'")
                    st.executeUpdate("DELETE FROM posts WHERE author_id = '${it.id}'")
                }
                ids.forEach { st.executeUpdate("DELETE FROM users WHERE id = '${it.id}'") }
            }
        }
    }

    /** The DB's own `(created_at DESC, id DESC)` order of an author's listed posts: the keyset oracle. */
    fun dbOrder(
        author: UUID,
        includeHidden: Boolean,
    ): List<String> =
        dataSource.connection.use { conn ->
            val hidden = if (includeHidden) "" else "AND is_auto_hidden = FALSE"
            conn.prepareStatement(
                "SELECT id FROM posts WHERE author_id = ? AND deleted_at IS NULL $hidden ORDER BY created_at DESC, id DESC",
            ).use { ps ->
                ps.setObject(1, author)
                ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
            }
        }

    suspend fun withApp(
        limiter: RateLimiter = InMemoryRateLimiter(),
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) {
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
                userProfileRoutes(UserProfileService(JdbcUserProfileReader(dataSource)))
                profilePostsRoutes(service, imageDeliveryUrls(null))
                globalTimelineRoutes(
                    GlobalTimelineService(JdbcPostsGlobalRepository(dataSource)),
                    TimelineReadRateLimiter(limiter),
                    imageDeliveryUrls(null),
                )
                timelineRoutes(
                    NearbyTimelineService(JdbcPostsTimelineRepository(dataSource)),
                    TimelineReadRateLimiter(limiter),
                    imageDeliveryUrls(null),
                )
            }
            block()
        }
    }

    suspend fun ApplicationTestBuilder.call(
        path: String,
        token: String?,
    ): Pair<HttpStatusCode, String> {
        val resp =
            createClient { install(ClientCN) { json() } }.get(path) {
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
            }
        return resp.status to resp.bodyAsText()
    }

    fun String.obj(): JsonObject = Json.parseToJsonElement(this).jsonObject

    fun JsonObject.posts(): List<JsonObject> = this["posts"]!!.jsonArray.map { it.jsonObject }

    fun JsonObject.ids(): List<String> = posts().map { it["id"]!!.jsonPrimitive.content }

    fun JsonObject.cursor(): String? = this["nextCursor"]?.jsonPrimitive?.content

    suspend fun ApplicationTestBuilder.pageIds(
        path: String,
        token: String,
    ): Pair<List<String>, String?> {
        val (status, body) = call(path, token)
        status shouldBe HttpStatusCode.OK
        return body.obj().ids() to body.obj().cursor()
    }

    // ---- author list ----

    "author list — newest first, liked_by_viewer scoped to the viewer, no coordinate keys, no upsell" {
        val v = seedUser()
        val t = seedUser()
        val other = seedUser()
        try {
            val p1 = seedPost(t.id, t0)
            val p2 = seedPost(t.id, t0.plusSeconds(60))
            val p3 = seedPost(t.id, t0.plusSeconds(120))
            like(v.id, p2, t0.plusSeconds(200))
            like(other.id, p3, t0.plusSeconds(201)) // a third user's like stays invisible to V
            withApp {
                val (status, body) = call("/api/v1/users/${t.id}/posts", v.token)
                status shouldBe HttpStatusCode.OK
                val o = body.obj()
                o.ids() shouldBe listOf(p3, p2, p1).map(UUID::toString)
                o.posts().map { it["liked_by_viewer"]!!.jsonPrimitive.boolean } shouldBe listOf(false, true, false)
                o.posts().forEach { post ->
                    post.containsKey("latitude") shouldBe false
                    post.containsKey("longitude") shouldBe false
                    post["city_name"]!!.jsonPrimitive.content shouldBe "Kota Uji"
                    post["authorUserId"]!!.jsonPrimitive.content shouldBe t.id.toString()
                }
                o.containsKey("upsell") shouldBe false
                o.cursor() shouldBe null
            }
        } finally {
            cleanup(v, t, other)
        }
    }

    "author list — 35 posts split 30 + 5 with a created_at tie at the page boundary" {
        val v = seedUser()
        val t = seedUser()
        try {
            // Index 5 and 4 (from the oldest) share a timestamp, and land at positions 30/31 newest-first.
            (0 until 35).forEach { i -> seedPost(t.id, t0.plusSeconds(if (i == 4) 5L else i.toLong())) }
            val expected = dbOrder(t.id, includeHidden = false)
            withApp {
                val (page1, c1) = pageIds("/api/v1/users/${t.id}/posts", v.token)
                page1 shouldBe expected.take(30)
                c1 shouldNotBe null
                val (page2, c2) = pageIds("/api/v1/users/${t.id}/posts?cursor=$c1", v.token)
                page2 shouldBe expected.drop(30)
                c2 shouldBe null
            }
        } finally {
            cleanup(v, t)
        }
    }

    "a malformed cursor is 400 invalid_cursor on both lists; a bad id is 400; no auth is 401" {
        val v = seedUser()
        try {
            withApp {
                for (path in listOf("/api/v1/users/${v.id}/posts?cursor=!!", "/api/v1/user/liked-posts?cursor=!!")) {
                    val (status, body) = call(path, v.token)
                    status shouldBe HttpStatusCode.BadRequest
                    body.obj()["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe "invalid_cursor"
                }
                val (bad, badBody) = call("/api/v1/users/not-a-uuid/posts", v.token)
                bad shouldBe HttpStatusCode.BadRequest
                badBody.obj()["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe "invalid_request"
                call("/api/v1/users/${v.id}/posts", null).first shouldBe HttpStatusCode.Unauthorized
                call("/api/v1/user/liked-posts", null).first shouldBe HttpStatusCode.Unauthorized
            }
        } finally {
            cleanup(v)
        }
    }

    "blocked in either direction is the constant 404, byte-identical to the profile read's" {
        val v = seedUser()
        val blockedByV = seedUser()
        val blockerOfV = seedUser()
        blockUser(v.id, blockedByV.id)
        blockUser(blockerOfV.id, v.id)
        try {
            seedPost(blockedByV.id, t0)
            seedPost(blockerOfV.id, t0)
            withApp {
                for (t in listOf(blockedByV, blockerOfV)) {
                    val (status, body) = call("/api/v1/users/${t.id}/posts", v.token)
                    status shouldBe HttpStatusCode.NotFound
                    body shouldBe NOT_FOUND
                    call("/api/v1/users/${t.id}", v.token).second shouldBe body
                }
            }
        } finally {
            cleanup(v, blockedByV, blockerOfV)
        }
    }

    "a block beats the private gate: 404, never 403, in both directions" {
        val v = seedUser()
        val a = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        val b = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        blockUser(v.id, a.id)
        blockUser(b.id, v.id)
        try {
            withApp {
                for (t in listOf(a, b)) call("/api/v1/users/${t.id}/posts", v.token) shouldBe (HttpStatusCode.NotFound to NOT_FOUND)
            }
        } finally {
            cleanup(v, a, b)
        }
    }

    "shadow-banned, deleted and unknown targets are the constant 404" {
        val v = seedUser()
        val banned = seedUser(shadowBanned = true)
        val gone = seedUser(deleted = true)
        try {
            seedPost(banned.id, t0)
            withApp {
                for (id in listOf(banned.id, gone.id, UUID.randomUUID())) {
                    call("/api/v1/users/$id/posts", v.token) shouldBe (HttpStatusCode.NotFound to NOT_FOUND)
                }
            }
        } finally {
            cleanup(v, banned, gone)
        }
    }

    "auto-hidden and deleted posts are excluded for other viewers" {
        val v = seedUser()
        val t = seedUser()
        try {
            val visible = seedPost(t.id, t0)
            seedPost(t.id, t0.plusSeconds(1), autoHidden = true)
            seedPost(t.id, t0.plusSeconds(2), deleted = true)
            withApp { pageIds("/api/v1/users/${t.id}/posts", v.token).first shouldBe listOf(visible.toString()) }
        } finally {
            cleanup(v, t)
        }
    }

    "own list — a shadow-banned, effectively-private author sees own posts incl. auto-hidden, not deleted, paginated" {
        val me = seedUser(subscriptionStatus = "premium_active", shadowBanned = true, privateOptIn = true)
        try {
            (0 until 33).forEach { i -> seedPost(me.id, t0.plusSeconds(i.toLong())) }
            seedPost(me.id, t0.plusSeconds(100), autoHidden = true)
            seedPost(me.id, t0.plusSeconds(101), deleted = true)
            val expected = dbOrder(me.id, includeHidden = true)
            expected.size shouldBe 34
            withApp {
                val (page1, c1) = pageIds("/api/v1/users/${me.id}/posts", me.token)
                page1 shouldBe expected.take(30)
                val (page2, c2) = pageIds("/api/v1/users/${me.id}/posts?cursor=$c1", me.token)
                page2 shouldBe expected.drop(30)
                c2 shouldBe null
            }
        } finally {
            cleanup(me)
        }
    }

    "private gate — non-follower 403 profile_private, follower 200; grace gates, a stale Free opt-in does not" {
        val v = seedUser()
        val f = seedUser()
        val premium = seedUser(subscriptionStatus = "premium_billing_retry", privateOptIn = true)
        val grace = seedUser(privateOptIn = true, privacyFlipAt = Instant.now().plus(1, ChronoUnit.DAYS))
        val stale = seedUser(privateOptIn = true)
        follow(f.id, premium.id)
        try {
            val p = seedPost(premium.id, t0)
            val s = seedPost(stale.id, t0)
            withApp {
                call("/api/v1/users/${premium.id}/posts", v.token) shouldBe (HttpStatusCode.Forbidden to PRIVATE)
                pageIds("/api/v1/users/${premium.id}/posts", f.token).first shouldBe listOf(p.toString())
                call("/api/v1/users/${grace.id}/posts", v.token) shouldBe (HttpStatusCode.Forbidden to PRIVATE)
                pageIds("/api/v1/users/${stale.id}/posts", v.token).first shouldBe listOf(s.toString())
            }
        } finally {
            cleanup(v, f, premium, grace, stale)
        }
    }

    "repository — authorPosts returns no rows for a blocked pair in either direction" {
        val v = seedUser()
        val a = seedUser()
        val b = seedUser()
        blockUser(v.id, a.id)
        blockUser(b.id, v.id)
        try {
            seedPost(a.id, t0)
            seedPost(b.id, t0)
            repository.authorPosts(v.id, a.id, null, null, 31).shouldBeEmpty()
            repository.authorPosts(v.id, b.id, null, null, 31).shouldBeEmpty()
        } finally {
            cleanup(v, a, b)
        }
    }

    // The read re-checks the private gate itself, so a caller that skips authorAccess (or an author who turns
    // private between that check and the read) still gets nothing; a follow lifts it, as in the route.
    "repository — authorPosts returns no rows for a gated private author, and the follower gets them" {
        val v = seedUser()
        val follower = seedUser()
        val p = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        follow(follower.id, p.id)
        try {
            seedPost(p.id, t0)
            repository.authorPosts(v.id, p.id, null, null, 31).shouldBeEmpty()
            repository.authorPosts(follower.id, p.id, null, null, 31).size shouldBe 1
        } finally {
            cleanup(v, follower, p)
        }
    }

    // ---- liked list ----

    "liked list — most recently liked first (not creation order), liked_by_viewer true, no coordinates" {
        val v = seedUser()
        val a = seedUser()
        try {
            val newer = seedPost(a.id, t0.plusSeconds(60))
            val older = seedPost(a.id, t0)
            like(v.id, newer, t0.plusSeconds(100))
            like(v.id, older, t0.plusSeconds(200))
            withApp {
                val o = call("/api/v1/user/liked-posts", v.token).second.obj()
                o.ids() shouldBe listOf(older, newer).map(UUID::toString)
                o.posts().forEach {
                    it["liked_by_viewer"]!!.jsonPrimitive.boolean shouldBe true
                    it.containsKey("latitude") shouldBe false
                    it.containsKey("longitude") shouldBe false
                }
                o.containsKey("upsell") shouldBe false
            }
        } finally {
            cleanup(v, a)
        }
    }

    "liked list — 32 likes in reverse creation order, own-post likes straddling the page boundary" {
        val v = seedUser()
        val a = seedUser()
        try {
            // Creation order c = 0..31; c 28..30 are V's own posts. Likes run newest-post-first, so the most
            // recently liked is c = 0: like order = c ascending, and the own likes sit at like ranks 29..31.
            val posts = (0 until 32).map { c -> seedPost(if (c in 28..30) v.id else a.id, t0.plusSeconds(c.toLong())) }
            posts.reversed().forEachIndexed { k, post -> like(v.id, post, t0.plusSeconds(1_000L + k)) }
            val expected = posts.map(UUID::toString)
            withApp {
                val (page1, c1) = pageIds("/api/v1/user/liked-posts", v.token)
                page1 shouldBe expected.take(30)
                c1 shouldNotBe null
                val (page2, c2) = pageIds("/api/v1/user/liked-posts?cursor=$c1", v.token)
                page2 shouldBe expected.drop(30)
                c2 shouldBe null
            }
        } finally {
            cleanup(v, a)
        }
    }

    "liked list — the seven-way exclusion matrix keeps only the followed private author's post" {
        val v = seedUser()
        val blockedByV = seedUser()
        val blockerOfV = seedUser()
        val banned = seedUser(shadowBanned = true)
        val plain = seedUser()
        val privateUnfollowed = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        val privateFollowed = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        blockUser(v.id, blockedByV.id)
        blockUser(blockerOfV.id, v.id)
        follow(v.id, privateFollowed.id)
        try {
            val keep = seedPost(privateFollowed.id, t0)
            listOf(
                seedPost(blockedByV.id, t0),
                seedPost(blockerOfV.id, t0),
                seedPost(banned.id, t0),
                seedPost(plain.id, t0, autoHidden = true),
                seedPost(plain.id, t0.plusSeconds(1), deleted = true),
                seedPost(privateUnfollowed.id, t0),
                keep,
            ).forEachIndexed { i, post -> like(v.id, post, t0.plusSeconds(100L + i)) }
            withApp { pageIds("/api/v1/user/liked-posts", v.token).first shouldBe listOf(keep.toString()) }
        } finally {
            cleanup(v, blockedByV, blockerOfV, banned, plain, privateUnfollowed, privateFollowed)
        }
    }

    "liked list — the grace window gates; a stale Free opt-in does not" {
        val v = seedUser()
        val grace = seedUser(privateOptIn = true, privacyFlipAt = Instant.now().plus(1, ChronoUnit.DAYS))
        val stale = seedUser(privateOptIn = true)
        try {
            val g = seedPost(grace.id, t0)
            val s = seedPost(stale.id, t0)
            like(v.id, g, t0.plusSeconds(100))
            like(v.id, s, t0.plusSeconds(101))
            withApp { pageIds("/api/v1/user/liked-posts", v.token).first shouldBe listOf(s.toString()) }
        } finally {
            cleanup(v, grace, stale)
        }
    }

    "liked list — a liked own post is listed exactly once, also for a shadow-banned liker" {
        val v = seedUser()
        val banned = seedUser(shadowBanned = true)
        try {
            val mine = seedPost(v.id, t0)
            like(v.id, mine, t0.plusSeconds(100))
            val bannedOwn = seedPost(banned.id, t0)
            like(banned.id, bannedOwn, t0.plusSeconds(100))
            withApp {
                pageIds("/api/v1/user/liked-posts", v.token).first shouldBe listOf(mine.toString())
                pageIds("/api/v1/user/liked-posts", banned.token).first shouldBe listOf(bannedOwn.toString())
            }
        } finally {
            cleanup(v, banned)
        }
    }

    "liked list — a liked own post leaves once deleted; a liked own auto-hidden post stays" {
        val v = seedUser()
        try {
            val deleted = seedPost(v.id, t0, deleted = true)
            val hidden = seedPost(v.id, t0.plusSeconds(1), autoHidden = true)
            val plain = seedPost(v.id, t0.plusSeconds(2))
            like(v.id, deleted, t0.plusSeconds(100))
            like(v.id, hidden, t0.plusSeconds(101))
            like(v.id, plain, t0.plusSeconds(102))
            withApp { pageIds("/api/v1/user/liked-posts", v.token).first shouldBe listOf(plain, hidden).map(UUID::toString) }
        } finally {
            cleanup(v)
        }
    }

    "liked list — two likes at one instant split across the 30/31 boundary by post id, one from each arm" {
        val v = seedUser()
        val a = seedUser()
        try {
            // Ranks 1..29 are strictly newer likes; ranks 30 and 31 share one like instant: V's own post (self
            // arm) and A's post (visible arm). The keyset must split them by post id DESC with no gap or repeat.
            val newer = (0 until 29).map { seedPost(a.id, t0.plusSeconds(it.toLong())) }
            newer.forEachIndexed { k, post -> like(v.id, post, t0.plusSeconds(2_000L - k)) }
            val own = seedPost(v.id, t0)
            val other = seedPost(a.id, t0)
            val tie = t0.plusSeconds(1_000)
            like(v.id, own, tie)
            like(v.id, other, tie)
            // Postgres orders uuid bytewise, which is the lexicographic order of the canonical lowercase string.
            val expected = newer.map(UUID::toString) + listOf(own, other).map(UUID::toString).sortedDescending()
            withApp {
                val (page1, c1) = pageIds("/api/v1/user/liked-posts", v.token)
                page1 shouldBe expected.take(30)
                c1 shouldNotBe null
                val (page2, c2) = pageIds("/api/v1/user/liked-posts?cursor=$c1", v.token)
                page2 shouldBe expected.drop(30)
                c2 shouldBe null
            }
        } finally {
            cleanup(v, a)
        }
    }

    "reply_count counts visible replies on all three lists; liked_by_viewer is per viewer on the author list" {
        val v = seedUser()
        val replier = seedUser()
        val banned = seedUser(shadowBanned = true)
        try {
            val p = seedPost(v.id, t0)
            like(v.id, p, t0.plusSeconds(100))
            reply(replier.id, p)
            reply(banned.id, p) // a shadow-banned replier is not counted
            withApp {
                // (path, viewer token, expected liked_by_viewer): the own list, the liked list, another viewer's read.
                val reads =
                    listOf(
                        Triple("/api/v1/users/${v.id}/posts", v.token, true),
                        Triple("/api/v1/user/liked-posts", v.token, true),
                        Triple("/api/v1/users/${v.id}/posts", replier.token, false),
                    )
                for ((path, token, liked) in reads) {
                    val post = call(path, token).second.obj().posts().single()
                    post["reply_count"]!!.jsonPrimitive.content shouldBe "1"
                    post["liked_by_viewer"]!!.jsonPrimitive.boolean shouldBe liked
                }
            }
        } finally {
            cleanup(v, replier, banned)
        }
    }

    "editedAt — the latest edit on edited posts in all three lists, absent on a never-edited post (timeline-card-edited-badge)" {
        val v = seedUser()
        val t = seedUser()
        try {
            val ownEdited = seedPost(v.id, t0)
            val ownUnedited = seedPost(v.id, t0.plusSeconds(10))
            val otherEdited = seedPost(t.id, t0.plusSeconds(20))
            PostEditsTestSupport.seedEdit(dataSource, ownEdited, v.id, "v1", t0.plusSeconds(60))
            PostEditsTestSupport.seedEdit(dataSource, otherEdited, t.id, "v1", t0.plusSeconds(70))
            PostEditsTestSupport.seedEdit(dataSource, otherEdited, t.id, "v2", t0.plusSeconds(80))
            like(v.id, otherEdited, t0.plusSeconds(100))
            withApp {
                fun List<JsonObject>.editedAt(id: UUID): String? =
                    first { it["id"]!!.jsonPrimitive.content == id.toString() }["editedAt"]?.jsonPrimitive?.content
                val own = call("/api/v1/users/${v.id}/posts", v.token).second.obj().posts()
                own.editedAt(ownEdited) shouldBe t0.plusSeconds(60).toString()
                own.editedAt(ownUnedited) shouldBe null
                val liked = call("/api/v1/user/liked-posts", v.token).second.obj().posts()
                liked.editedAt(otherEdited) shouldBe t0.plusSeconds(80).toString()
                val author = call("/api/v1/users/${t.id}/posts", v.token).second.obj().posts()
                author.editedAt(otherEdited) shouldBe t0.plusSeconds(80).toString()
            }
        } finally {
            cleanup(v, t)
        }
    }

    "liked list — unliking removes the post" {
        val v = seedUser()
        val a = seedUser()
        try {
            val p = seedPost(a.id, t0)
            like(v.id, p, t0.plusSeconds(100))
            exec("DELETE FROM post_likes WHERE user_id = ? AND post_id = ?", v.id, p)
            withApp { pageIds("/api/v1/user/liked-posts", v.token).first.shouldBeEmpty() }
        } finally {
            cleanup(v, a)
        }
    }

    // ---- the timelines follow the same gate ----

    "an effectively-private author's posts reach a follower's Global and Nearby timelines, not a non-follower's" {
        val v = seedUser()
        val f = seedUser()
        val a = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        val b = seedUser()
        follow(f.id, a.id)
        follow(a.id, b.id)
        try {
            // The two newest posts in the table, so page 1 of both timelines reaches them whatever else is seeded.
            val public = seedPost(b.id, Instant.now())
            val p = seedPost(a.id, Instant.now().plusSeconds(1))
            withApp {
                call("/api/v1/users/${a.id}/posts", v.token).first shouldBe HttpStatusCode.Forbidden // the gate is real
                val nearby = "/api/v1/timeline/nearby?lat=-10.5&lng=105.0&radius_m=${NearbyTimelineService.FREE_RADIUS_M}"
                for (timeline in listOf("/api/v1/timeline/global", nearby)) {
                    val stranger = pageIds(timeline, v.token).first
                    stranger shouldNotContain p.toString()
                    stranger shouldContain public.toString()
                    pageIds(timeline, f.token).first shouldContain p.toString()
                }
                val (status, body) = call("/api/v1/users/${a.id}", v.token)
                status shouldBe HttpStatusCode.OK
                for (count in listOf("postCount", "followerCount", "followingCount")) {
                    body.obj()[count]!!.jsonPrimitive.long shouldBe 1L
                }
            }
        } finally {
            cleanup(v, f, a, b)
        }
    }

    // ---- no limiter ----

    "a hard-capped Free user still reads both lists (200, no upsell) and the timeline buckets are untouched" {
        val v = seedUser()
        val a = seedUser()
        try {
            val p = seedPost(a.id, t0)
            like(v.id, p, t0.plusSeconds(100))
            val limiter = CountingRateLimiter(InMemoryRateLimiter())
            repeat(TimelineReadRateLimiter.ROLLING_CAPACITY) {
                limiter.tryAcquire(
                    userId = v.id,
                    key = TimelineReadRateLimiter.rollingKey(v.id),
                    capacity = TimelineReadRateLimiter.ROLLING_CAPACITY,
                    ttl = TimelineReadRateLimiter.WINDOW_TTL,
                )
            }
            withApp(limiter) {
                val global = call("/api/v1/timeline/global", v.token).second.obj()
                global["upsell"]!!.jsonObject["hard"]!!.jsonPrimitive.boolean shouldBe true // the cap is real
                val before = limiter.acquires.size
                for (path in listOf("/api/v1/users/${a.id}/posts", "/api/v1/user/liked-posts")) {
                    val (status, body) = call(path, v.token)
                    status shouldBe HttpStatusCode.OK
                    body.obj().ids() shouldBe listOf(p.toString())
                    body.obj().containsKey("upsell") shouldBe false
                }
                limiter.acquires.size shouldBe before
            }
        } finally {
            cleanup(v, a)
        }
    }
})
