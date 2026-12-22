package id.nearyou.app.timeline

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.installAppStatusPages
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.image.imageDeliveryUrls
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.sql.Date
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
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
            maximumPoolSize = 4
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

@Tags("database")
class NearbyTimelineServiceTest : StringSpec({

    val dataSource = hikari()
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-timeline")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val timeline = JdbcPostsTimelineRepository(dataSource)
    val service = NearbyTimelineService(timeline)
    val rateLimiter = TimelineReadRateLimiter(InMemoryRateLimiter())

    fun seedUser(
        username: String? = null,
        displayName: String = "Timeline Tester",
    ): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (
                    id, username, display_name, date_of_birth, invite_code_prefix
                ) VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, username ?: "tl_$short")
                ps.setString(3, displayName)
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "t${short.take(7)}")
                ps.executeUpdate()
            }
        }
        val token = jwtIssuer.issueAccessToken(id, tokenVersion = 0)
        return id to token
    }

    fun seedPost(
        authorId: UUID,
        lat: Double,
        lng: Double,
        autoHidden: Boolean = false,
        content: String = "post-${UUID.randomUUID().toString().take(6)}",
    ): UUID {
        val id = UUID.randomUUID()
        // Tests insert directly into posts (NOT via the Nearby read path) so display ==
        // actual is fine. This file is a test fixture; it bypasses the lint rule by
        // sitting under src/test/.
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden)
                VALUES (?, ?, ?,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                  ?)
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

    fun cleanup(vararg userIds: UUID) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                // V8 post_replies.author_id uses ON DELETE RESTRICT, so we must
                // hard-delete any reply rows these users authored BEFORE the user
                // rows can be removed. Deleting their posts first cascades replies
                // ON THEIR posts, but not replies they authored elsewhere.
                userIds.forEach {
                    st.executeUpdate("DELETE FROM post_replies WHERE author_id = '$it'")
                    st.executeUpdate("DELETE FROM posts WHERE author_id = '$it'")
                    st.executeUpdate("DELETE FROM users WHERE id = '$it'")
                }
            }
        }
    }

    fun seedReply(
        postId: UUID,
        authorId: UUID,
        deletedAt: java.time.Instant? = null,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO post_replies (post_id, author_id, content, deleted_at) VALUES (?, ?, ?, ?)",
            ).use { ps ->
                ps.setObject(1, postId)
                ps.setObject(2, authorId)
                ps.setString(3, "r-${UUID.randomUUID().toString().take(6)}")
                if (deletedAt != null) {
                    ps.setTimestamp(4, java.sql.Timestamp.from(deletedAt))
                } else {
                    ps.setNull(4, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                }
                ps.executeUpdate()
            }
        }
    }

    fun seedShadowBannedUser(): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (
                    id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned
                ) VALUES (?, ?, ?, ?, ?, TRUE)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "sb_$short")
                ps.setString(3, "Shadow Banned")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "s${short.take(7)}")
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
            conn.prepareStatement(
                "INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
            ).use { ps ->
                ps.setObject(1, blocker)
                ps.setObject(2, blocked)
                ps.executeUpdate()
            }
        }
    }

    fun setHideDistance(
        userId: UUID,
        optIn: Boolean,
        subscriptionStatus: String = "premium_active",
        shadowBanned: Boolean = false,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "UPDATE users SET hide_distance_opt_in = ?, subscription_status = ?, is_shadow_banned = ? WHERE id = ?",
            ).use { ps ->
                ps.setBoolean(1, optIn)
                ps.setString(2, subscriptionStatus)
                ps.setBoolean(3, shadowBanned)
                ps.setObject(4, userId)
                ps.executeUpdate()
            }
        }
    }

    fun setSubscriptionStatus(
        userId: UUID,
        subscriptionStatus: String,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE users SET subscription_status = ? WHERE id = ?").use { ps ->
                ps.setString(1, subscriptionStatus)
                ps.setObject(2, userId)
                ps.executeUpdate()
            }
        }
    }

    suspend fun withTimeline(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) {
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
                installAppStatusPages()
                install(Authentication) { configureUserJwt(keys, users, java.time.Instant::now) }
                // Unconfigured delivery-URL builder (null config) — this spec does not assert imageUrl;
                // the image-attached-posts surfacing is covered by ImageUrlSurfacingTest.
                timelineRoutes(service, rateLimiter, imageDeliveryUrls(null))
            }
            block()
        }
    }

    "happy path — Jakarta viewer sees nearby posts ordered DESC by created_at" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            // Three posts ~1km from Jakarta center; tiny created_at staggering.
            val p1 = seedPost(author, -6.200, 106.800)
            Thread.sleep(10)
            val p2 = seedPost(author, -6.205, 106.805)
            Thread.sleep(10)
            val p3 = seedPost(author, -6.210, 106.810)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                val ids = body["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids shouldBe listOf(p3.toString(), p2.toString(), p1.toString())
                // Each post item carries exactly the documented keys.
                val first = body["posts"]!!.jsonArray.first().jsonObject
                first.keys shouldBe TIMELINE_POST_KEYS + "distanceM"
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "author identity — camelCase values from visible_users on every post, incl. two posts by one author" {
        val (viewer, vt) = seedUser()
        val short = UUID.randomUUID().toString().replace("-", "").take(8)
        val (authorA, _) = seedUser(username = "idn_$short", displayName = "Raka Pratama")
        val (authorB, _) = seedUser(displayName = "Dewi Lestari")
        try {
            // Same author on two posts + a second author on a third (identity must be
            // correct per-row, not just on a single fixture).
            val a1 = seedPost(authorA, -6.200, 106.800)
            Thread.sleep(10)
            val a2 = seedPost(authorA, -6.201, 106.801)
            Thread.sleep(10)
            val b1 = seedPost(authorB, -6.202, 106.802)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val posts =
                    Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!
                        .jsonArray.associateBy { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                listOf(a1, a2).forEach { postId ->
                    val item = posts[postId.toString()]!!.jsonObject
                    item["authorUsername"]!!.jsonPrimitive.content shouldBe "idn_$short"
                    item["authorDisplayName"]!!.jsonPrimitive.content shouldBe "Raka Pratama"
                }
                posts[b1.toString()]!!.jsonObject["authorDisplayName"]!!.jsonPrimitive.content shouldBe "Dewi Lestari"
                // Exact camelCase wire — the snake_case variants must NOT exist.
                posts.values.forEach { item ->
                    val keys = (item as JsonObject).keys
                    keys.contains("author_username") shouldBe false
                    keys.contains("author_display_name") shouldBe false
                }
            }
        } finally {
            cleanup(viewer, authorA, authorB)
        }
    }

    "cursor pagination — page 1 of 30, page 2 of remaining" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            // 35 posts within radius
            for (i in 0 until 35) {
                seedPost(author, -6.200 + i * 0.0001, 106.800)
                Thread.sleep(2)
            }
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                val r1 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                r1.status shouldBe HttpStatusCode.OK
                val b1 = Json.parseToJsonElement(r1.bodyAsText()).jsonObject
                b1["posts"]!!.jsonArray shouldHaveSize 30
                val cursor = b1["nextCursor"]!!.jsonPrimitive.content
                val r2 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000&cursor=$cursor") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                r2.status shouldBe HttpStatusCode.OK
                val b2 = Json.parseToJsonElement(r2.bodyAsText()).jsonObject
                b2["posts"]!!.jsonArray shouldHaveSize 5
                // No overlap.
                val ids1 = b1["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                val ids2 = b2["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                (ids1 intersect ids2).isEmpty() shouldBe true
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "radius filter — post outside radius excluded" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val near = seedPost(author, -6.201, 106.801) // ~150m from -6.2,106.8
            val far = seedPost(author, -7.000, 107.500) // ~110km
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids shouldBe listOf(near.toString())
                ids.contains(far.toString()) shouldBe false
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "auto-hidden post excluded (visible_posts view filters is_auto_hidden = TRUE)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val visible = seedPost(author, -6.200, 106.800)
            val hidden = seedPost(author, -6.201, 106.801, autoHidden = true)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids shouldBe listOf(visible.toString())
                ids.contains(hidden.toString()) shouldBe false
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "bidirectional block exclusion — A blocked B (viewer = A): B's post hidden" {
        val (a, ta) = seedUser()
        val (b, _) = seedUser()
        try {
            val bp = seedPost(b, -6.200, 106.800)
            // A blocks B
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)").use { ps ->
                    ps.setObject(1, a)
                    ps.setObject(2, b)
                    ps.executeUpdate()
                }
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $ta")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids.contains(bp.toString()) shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "bidirectional block exclusion — B blocked A (viewer = A): B's post hidden" {
        val (a, ta) = seedUser()
        val (b, _) = seedUser()
        try {
            val bp = seedPost(b, -6.200, 106.800)
            // B blocks A — viewer A should still NOT see B's posts.
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)").use { ps ->
                    ps.setObject(1, b)
                    ps.setObject(2, a)
                    ps.executeUpdate()
                }
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $ta")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids.contains(bp.toString()) shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "out-of-envelope coordinates — 400 location_out_of_bounds (NY)" {
        val (viewer, vt) = seedUser()
        try {
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=40.0&lng=-74.0&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.BadRequest
                Json.parseToJsonElement(resp.bodyAsText())
                    .jsonObject["error"]!!.jsonObject["code"]!!
                    .jsonPrimitive.content shouldBe "location_out_of_bounds"
            }
        } finally {
            cleanup(viewer)
        }
    }

    "radius bounds — only the discrete {10,20,50,100} km set is accepted; others are 400 radius_out_of_bounds" {
        val (viewer, vt) = seedUser()
        try {
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                // Below the set (50), an in-range non-member (15000), and above the set (200000)
                // all → 400 radius_out_of_bounds. (Pins the discrete-set replacement of the prior
                // continuous [100, 50000] range: 100 is now rejected, 100000 is now in-set.)
                listOf(50, 15000, 200000).forEach { bad ->
                    val resp =
                        client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=$bad") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                    resp.status shouldBe HttpStatusCode.BadRequest
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["error"]!!.jsonObject["code"]!!
                        .jsonPrimitive.content shouldBe "radius_out_of_bounds"
                }
                // The Free-allowed set member (20 km) clears both the bounds + tier checks.
                client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                    header(HttpHeaders.Authorization, "Bearer $vt")
                }.status shouldBe HttpStatusCode.OK
            }
        } finally {
            cleanup(viewer)
        }
    }

    "radius premium gate — Free viewer: 20 km admitted, other set members 403 radius_premium_only" {
        val (viewer, vt) = seedUser() // Free by default (subscription_status defaults to free)
        try {
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                // Free at the default 20 km → admitted (not tier-rejected).
                client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                    header(HttpHeaders.Authorization, "Bearer $vt")
                }.status shouldBe HttpStatusCode.OK
                // Free at any Premium-only set member (incl. the smallest, 10 km — no
                // "smaller-is-fine" exception, design Decision 3) → 403 with the
                // radius_premium_only respondError envelope (task 2.7 body shape).
                listOf(10000, 50000, 100000).forEach { premiumRadius ->
                    val resp =
                        client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=$premiumRadius") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                    resp.status shouldBe HttpStatusCode.Forbidden
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["error"]!!.jsonObject["code"]!!
                        .jsonPrimitive.content shouldBe "radius_premium_only"
                }
            }
        } finally {
            cleanup(viewer)
        }
    }

    "radius premium gate — Premium (premium_active + premium_billing_retry) may use any set member" {
        val (active, at) = seedUser()
        val (grace, gt) = seedUser()
        try {
            setSubscriptionStatus(active, "premium_active")
            setSubscriptionStatus(grace, "premium_billing_retry")
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                listOf(10000, 20000, 50000, 100000).forEach { r ->
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=$r") {
                        header(HttpHeaders.Authorization, "Bearer $at")
                    }.status shouldBe HttpStatusCode.OK
                }
                // The 7-day billing-retry grace counts as Premium for the radius gate (hide-distance predicate).
                client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=100000") {
                    header(HttpHeaders.Authorization, "Bearer $gt")
                }.status shouldBe HttpStatusCode.OK
            }
        } finally {
            cleanup(active, grace)
        }
    }

    "auth required — 401 without JWT" {
        withTimeline {
            createClient { install(ClientCN) { json() } }
                .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000")
                .status shouldBe HttpStatusCode.Unauthorized
        }
    }

    "editedAt — the latest edit on an edited post, absent on a never-edited post (timeline-card-edited-badge)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val edited = seedPost(author, -6.200, 106.800)
            val unedited = seedPost(author, -6.200, 106.800)
            // Whole-second instants: the wire carries Instant.toString(), so equality is exact (no CI micros drift).
            val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            PostEditsTestSupport.seedEdit(dataSource, edited, author, "v1", now.minus(2, ChronoUnit.HOURS))
            PostEditsTestSupport.seedEdit(dataSource, edited, author, "v2", now.minus(1, ChronoUnit.HOURS))
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val posts = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray.map { it.jsonObject }
                val editedPost = posts.first { it["id"]!!.jsonPrimitive.content == edited.toString() }
                Instant.parse(editedPost["editedAt"]!!.jsonPrimitive.content) shouldBe now.minus(1, ChronoUnit.HOURS)
                editedPost.keys shouldBe TIMELINE_POST_KEYS + "distanceM" + "editedAt"
                editedPost["distanceM"]!!.jsonPrimitive.content.toDouble() shouldBe 5000.0
                posts.first { it["id"]!!.jsonPrimitive.content == unedited.toString() }.containsKey("editedAt") shouldBe false
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "liked_by_viewer — true when caller has liked the post" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)").use { ps ->
                    ps.setObject(1, p)
                    ps.setObject(2, viewer)
                    ps.executeUpdate()
                }
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post["liked_by_viewer"]!!.jsonPrimitive.content shouldBe "true"
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "liked_by_viewer — false when caller has not liked the post" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post["liked_by_viewer"]!!.jsonPrimitive.content shouldBe "false"
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "liked_by_viewer — key present on every post in the response" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val posts = (0 until 5).map { seedPost(author, -6.200 + it * 0.0001, 106.800) }
            // Like only some of them to cover the mixed case.
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)").use { ps ->
                    ps.setObject(1, posts[0])
                    ps.setObject(2, viewer)
                    ps.executeUpdate()
                    ps.setObject(1, posts[2])
                    ps.setObject(2, viewer)
                    ps.executeUpdate()
                }
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                arr.forEach { (it as JsonObject).containsKey("liked_by_viewer") shouldBe true }
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "liked_by_viewer — cardinality invariant: 35 visible posts with 7 liked → 35 returned, not 42" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val posts =
                (0 until 35).map {
                    seedPost(author, -6.200 + it * 0.0001, 106.800)
                        .also { _ -> Thread.sleep(2) }
                }
            // Like 7 of them.
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)").use { ps ->
                    posts.take(7).forEach { pid ->
                        ps.setObject(1, pid)
                        ps.setObject(2, viewer)
                        ps.executeUpdate()
                    }
                }
            }
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                val r1 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                val b1 = Json.parseToJsonElement(r1.bodyAsText()).jsonObject
                b1["posts"]!!.jsonArray shouldHaveSize 30
                val cursor = b1["nextCursor"]!!.jsonPrimitive.content
                val r2 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000&cursor=$cursor") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                val b2 = Json.parseToJsonElement(r2.bodyAsText()).jsonObject
                b2["posts"]!!.jsonArray shouldHaveSize 5
                val ids1 = b1["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                val ids2 = b2["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                (ids1 + ids2).size shouldBe 35
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "invalid cursor — 400 invalid_cursor" {
        val (viewer, vt) = seedUser()
        try {
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000&cursor=not-a-real-cursor") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.BadRequest
                Json.parseToJsonElement(resp.bodyAsText())
                    .jsonObject["error"]!!.jsonObject["code"]!!
                    .jsonPrimitive.content shouldBe "invalid_cursor"
            }
        } finally {
            cleanup(viewer)
        }
    }

    // ---- V8: reply_count tests ----

    "reply_count — 0 for post with no replies" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                val post = arr.first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                (post as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "0"
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "reply_count — exact count when multiple visible replies exist" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        val (replier, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            seedReply(p, replier)
            seedReply(p, replier)
            seedReply(p, replier)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                val post = arr.first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                (post as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "3"
            }
        } finally {
            cleanup(viewer, author, replier)
        }
    }

    "reply_count — excludes shadow-banned repliers via visible_users JOIN" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        val (replierVisible, _) = seedUser()
        val replierBanned = seedShadowBannedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            // 3 replies: 2 visible + 1 shadow-banned → reply_count = 2.
            seedReply(p, replierVisible)
            seedReply(p, replierVisible)
            seedReply(p, replierBanned)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                val post = arr.first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                (post as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "2"
            }
        } finally {
            cleanup(viewer, author, replierVisible, replierBanned)
        }
    }

    "reply_count — excludes soft-deleted replies" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        val (replier, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            seedReply(p, replier)
            seedReply(p, replier)
            seedReply(p, replier)
            seedReply(p, replier, deletedAt = java.time.Instant.now())
            seedReply(p, replier, deletedAt = java.time.Instant.now())
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                val post = arr.first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                (post as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "3"
            }
        } finally {
            cleanup(viewer, author, replier)
        }
    }

    "reply_count — does NOT apply viewer-block exclusion (privacy tradeoff)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        val (replierOk1, _) = seedUser()
        val (replierOk2, _) = seedUser()
        val (replierBlocked, _) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800)
            // Viewer blocks replierBlocked — their reply is still counted.
            insertBlock(viewer, replierBlocked)
            seedReply(p, replierOk1)
            seedReply(p, replierOk2)
            seedReply(p, replierBlocked)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                val post = arr.first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                (post as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "3"
            }
        } finally {
            cleanup(viewer, author, replierOk1, replierOk2, replierBlocked)
        }
    }

    "reply_count — key present on every post" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            repeat(3) {
                seedPost(author, -6.200 + it * 0.0001, 106.800)
                Thread.sleep(2)
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                arr.forEach { (it as JsonObject).containsKey("reply_count") shouldBe true }
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "reply_count — LATERAL cardinality invariant: 5 posts with 20 total replies → 5 rows, not 25" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        val (replier, _) = seedUser()
        try {
            val posts =
                (0 until 5).map {
                    seedPost(author, -6.200 + it * 0.0001, 106.800).also { Thread.sleep(2) }
                }
            // Spread 20 replies across the 5 posts (4 each).
            posts.forEach { pid -> repeat(4) { seedReply(pid, replier) } }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                arr shouldHaveSize 5
                arr.forEach { (it as JsonObject)["reply_count"]!!.jsonPrimitive.content shouldBe "4" }
            }
        } finally {
            cleanup(viewer, author, replier)
        }
    }

    // ---- V11: city_name tests (nearby-timeline spec delta) ----
    //
    // Session 1 note: admin_regions is empty in this session, so real trigger-populated
    // matches are covered by Session 2's MigrationV11SmokeTest once the polygon seed lands.
    // These scenarios exercise the trigger's caller-override guard to simulate a populated
    // row, plus the NULL-as-"" path with the default seedPost (trigger falls through to
    // step 4 → NULL with an empty admin_regions table).

    fun seedPostWithCity(
        authorId: UUID,
        cityName: String?,
        lat: Double = -6.200,
        lng: Double = 106.800,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, is_auto_hidden, city_name)
                VALUES (?, ?, ?,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography,
                  FALSE, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, authorId)
                ps.setString(3, "post-${id.toString().take(6)}")
                ps.setDouble(4, lng)
                ps.setDouble(5, lat)
                ps.setDouble(6, lng)
                ps.setDouble(7, lat)
                if (cityName != null) ps.setString(8, cityName) else ps.setNull(8, java.sql.Types.VARCHAR)
                ps.executeUpdate()
            }
        }
        return id
    }

    "city_name — key present on every Nearby post and is always a string" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            seedPostWithCity(author, cityName = "Jakarta Pusat", lat = -6.200, lng = 106.800)
            Thread.sleep(2)
            seedPostWithCity(author, cityName = null, lat = -6.201, lng = 106.801)
            Thread.sleep(2)
            seedPostWithCity(author, cityName = "Jakarta Selatan", lat = -6.202, lng = 106.802)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val arr = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                arr.forEach {
                    val obj = it as JsonObject
                    obj.containsKey("city_name") shouldBe true
                    obj["city_name"]!!.jsonPrimitive.isString shouldBe true
                }
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "city_name — reflects trigger-populated (or override-supplied) value on Nearby" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPostWithCity(author, cityName = "Surabaya", lat = -6.200, lng = 106.800)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post["city_name"]!!.jsonPrimitive.content shouldBe "Surabaya"
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "city_name — empty string for Nearby post whose underlying row is NULL" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            // Deep Indian Ocean (>50km from any kabupaten even with 12nm maritime
            // buffer applied). cityName=null + trigger step 4 ⇒ NULL underlying row.
            // Viewer + post both inside the envelope [-11, 6.5] × [94, 142], within
            // the 5km radius filter.
            val p = seedPostWithCity(author, cityName = null, lat = -10.500, lng = 105.000)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-10.5&lng=105.0&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post["city_name"]!!.jsonPrimitive.content shouldBe ""
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    // ---- shadow-ban-feed-self-visibility: own-content self arm ----
    //
    // The Nearby query is a two-arm UNION ALL since shadow-ban-feed-self-visibility:
    // a visible_posts arm for everyone else's posts + a raw-posts self arm scoped to
    // author_id = :viewer AND deleted_at IS NULL, so a shadow-banned author keeps
    // seeing their own posts. These tests pin the nearby-timeline spec's
    // self-visibility scenarios. The existing seedShadowBannedUser() helper returns
    // no JWT (it seeds non-callers), so self-visibility tests seed a normal user and
    // flip the flag via setShadowBanned.

    fun setShadowBanned(
        userId: UUID,
        banned: Boolean,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE users SET is_shadow_banned = ? WHERE id = ?").use { ps ->
                ps.setBoolean(1, banned)
                ps.setObject(2, userId)
                ps.executeUpdate()
            }
        }
    }

    fun softDeletePost(postId: UUID) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE posts SET deleted_at = NOW() WHERE id = ?").use { ps ->
                ps.setObject(1, postId)
                ps.executeUpdate()
            }
        }
    }

    "self-visibility — shadow-banned author sees own in-radius post with all fields populated" {
        val short = UUID.randomUUID().toString().replace("-", "").take(8)
        val (author, at) = seedUser(username = "sbn_$short", displayName = "Banned Author")
        val (replier, _) = seedUser()
        try {
            setShadowBanned(author, true)
            val p = seedPostWithCity(author, cityName = "Jakarta Pusat")
            seedReply(p, replier)
            // The author likes their own post — pins the post_likes LEFT JOIN on self rows.
            dataSource.connection.use { conn ->
                conn.prepareStatement("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)").use { ps ->
                    ps.setObject(1, p)
                    ps.setObject(2, author)
                    ps.executeUpdate()
                }
            }
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $at")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post.keys shouldBe TIMELINE_POST_KEYS + "distanceM"
                post["distanceM"]!!.jsonPrimitive.content.toDouble() shouldBe 5000.0
                post["liked_by_viewer"]!!.jsonPrimitive.content shouldBe "true"
                post["reply_count"]!!.jsonPrimitive.content shouldBe "1"
                post["city_name"]!!.jsonPrimitive.content shouldBe "Jakarta Pusat"
                // Identity from the self arm's raw users join (no visible_users row exists).
                post["authorUsername"]!!.jsonPrimitive.content shouldBe "sbn_$short"
                post["authorDisplayName"]!!.jsonPrimitive.content shouldBe "Banned Author"
            }
        } finally {
            cleanup(author, replier)
        }
    }

    "self-visibility — shadow-banned author's post stays hidden from a second user" {
        val (author, _) = seedUser()
        val (other, ot) = seedUser()
        try {
            setShadowBanned(author, true)
            val p = seedPost(author, -6.200, 106.800)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $ot")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids.contains(p.toString()) shouldBe false
            }
        } finally {
            cleanup(author, other)
        }
    }

    "self-visibility — un-shadow-banning restores visibility for both viewers" {
        val (author, at) = seedUser()
        val (other, ot) = seedUser()
        try {
            setShadowBanned(author, true)
            val p = seedPost(author, -6.200, 106.800)
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }

                fun postIds(body: String): List<String> =
                    Json.parseToJsonElement(body).jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                // While banned: the author sees the post (self arm); the second user does not.
                val bannedAuthor =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $at")
                    }
                postIds(bannedAuthor.bodyAsText()).contains(p.toString()) shouldBe true
                val bannedOther =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $ot")
                    }
                postIds(bannedOther.bodyAsText()).contains(p.toString()) shouldBe false
                // Flip the flag back — no other state change required.
                setShadowBanned(author, false)
                val restoredAuthor =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $at")
                    }
                postIds(restoredAuthor.bodyAsText()).contains(p.toString()) shouldBe true
                val restoredOther =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $ot")
                    }
                postIds(restoredOther.bodyAsText()).contains(p.toString()) shouldBe true
            }
        } finally {
            cleanup(author, other)
        }
    }

    "self-visibility — author does NOT see their own soft-deleted post" {
        val (author, at) = seedUser()
        try {
            // Shadow-banned so the row could ONLY come back via the self arm —
            // pins the self arm's deleted_at IS NULL predicate specifically.
            setShadowBanned(author, true)
            val p = seedPost(author, -6.200, 106.800)
            softDeletePost(p)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $at")
                        }
                val ids =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                ids.contains(p.toString()) shouldBe false
            }
        } finally {
            cleanup(author)
        }
    }

    "self-visibility — author sees their own auto-hidden post; a second user does not" {
        val (author, at) = seedUser()
        val (other, ot) = seedUser()
        try {
            val p = seedPost(author, -6.200, 106.800, autoHidden = true)
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }

                fun postIds(body: String): List<String> =
                    Json.parseToJsonElement(body).jsonObject["posts"]!!.jsonArray
                        .map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                val authorResp =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $at")
                    }
                postIds(authorResp.bodyAsText()).contains(p.toString()) shouldBe true
                val otherResp =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $ot")
                    }
                postIds(otherResp.bodyAsText()).contains(p.toString()) shouldBe false
            }
        } finally {
            cleanup(author, other)
        }
    }

    "self-visibility — cursor pagination with own shadow-banned posts interleaved across the page-30 boundary" {
        val (viewer, vt) = seedUser()
        val (other, _) = seedUser()
        try {
            setShadowBanned(viewer, true)
            val ownIds = mutableSetOf<String>()
            val allIds = mutableSetOf<String>()
            // 35 eligible posts, alternating other/own by created_at so the viewer's
            // own posts land on BOTH sides of the page-30 boundary (page 2 = the 5
            // oldest = indices 0..4, which include own posts at indices 1 and 3).
            for (i in 0 until 35) {
                val authorId = if (i % 2 == 1) viewer else other
                val id = seedPost(authorId, -6.200 + i * 0.0001, 106.800)
                if (authorId == viewer) ownIds += id.toString()
                allIds += id.toString()
                Thread.sleep(10)
            }
            withTimeline {
                val client = createClient { install(ClientCN) { json() } }
                val r1 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                r1.status shouldBe HttpStatusCode.OK
                val b1 = Json.parseToJsonElement(r1.bodyAsText()).jsonObject
                b1["posts"]!!.jsonArray shouldHaveSize 30
                val cursor = b1["nextCursor"]!!.jsonPrimitive.content
                val r2 =
                    client.get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000&cursor=$cursor") {
                        header(HttpHeaders.Authorization, "Bearer $vt")
                    }
                r2.status shouldBe HttpStatusCode.OK
                val b2 = Json.parseToJsonElement(r2.bodyAsText()).jsonObject
                b2["posts"]!!.jsonArray shouldHaveSize 5
                val ids1 = b1["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                val ids2 = b2["posts"]!!.jsonArray.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }.toSet()
                // No duplicates, no gaps: the union is exactly the 35 eligible rows.
                (ids1 intersect ids2).isEmpty() shouldBe true
                (ids1 + ids2) shouldBe allIds
                // Own posts appear on BOTH pages.
                (ids1 intersect ownIds).isNotEmpty() shouldBe true
                (ids2 intersect ownIds).isNotEmpty() shouldBe true
            }
        } finally {
            cleanup(viewer, other)
        }
    }

    "self-visibility — reply_count stays viewer-independent on self rows (author's own reply not counted)" {
        val (author, at) = seedUser()
        val (replier1, _) = seedUser()
        val (replier2, _) = seedUser()
        try {
            setShadowBanned(author, true)
            val p = seedPost(author, -6.200, 106.800)
            seedReply(p, replier1)
            seedReply(p, replier2)
            // The shadow-banned author's own reply — excluded by the counter's
            // visible_users JOIN even in the author's own feed (counts are public
            // and viewer-independent).
            seedReply(p, author)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $at")
                        }
                val post =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                post["reply_count"]!!.jsonPrimitive.content shouldBe "2"
            }
        } finally {
            cleanup(author, replier1, replier2)
        }
    }

    // ── hide-distance capability ──────────────────────────────────────────────────────────

    "hide-distance — author with effective-Premium hide omits distanceM for every viewer; city/like/reply stay" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.201, 106.801)
            setHideDistance(author, optIn = true, subscriptionStatus = "premium_active")
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                item.containsKey("distanceM") shouldBe false
                item.containsKey("city_name") shouldBe true
                item.containsKey("liked_by_viewer") shouldBe true
                item.containsKey("reply_count") shouldBe true
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "hide-distance — viewer with effective-Premium hide omits distanceM on every post" {
        val (viewer, vt) = seedUser()
        val (authorA, _) = seedUser()
        val (authorB, _) = seedUser()
        try {
            val a = seedPost(authorA, -6.201, 106.801)
            val b = seedPost(authorB, -6.202, 106.802)
            // Authors are plain Free / non-hiding; only the VIEWER hides.
            setHideDistance(viewer, optIn = true, subscriptionStatus = "premium_active")
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val posts = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                posts.map { it.jsonObject }.forEach { it.containsKey("distanceM") shouldBe false }
                posts.map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
                    .toSet() shouldBe setOf(a.toString(), b.toString())
            }
        } finally {
            cleanup(viewer, authorA, authorB)
        }
    }

    "hide-distance — both sides off: distanceM is the shown distance" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.201, 106.801) // ~150 m from -6.2,106.8
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                // Meters rounded to the shown kilometre (5 km floor), NOT a formatted string.
                item["distanceM"]!!.jsonPrimitive.content.toDouble() shouldBe 5000.0
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "hide-distance — premium_billing_retry author is effective (distanceM omitted)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.201, 106.801)
            setHideDistance(author, optIn = true, subscriptionStatus = "premium_billing_retry")
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                item.containsKey("distanceM") shouldBe false
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "hide-distance — free author with a stale TRUE flag is NOT effective (distanceM shown)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p = seedPost(author, -6.201, 106.801)
            setHideDistance(author, optIn = true, subscriptionStatus = "free")
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                item.containsKey("distanceM") shouldBe true
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "hide-distance — viewer-on leaves ordering and the result set unchanged (only the number drops)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            val p1 = seedPost(author, -6.200, 106.800)
            Thread.sleep(10)
            val p2 = seedPost(author, -6.205, 106.805)
            Thread.sleep(10)
            val p3 = seedPost(author, -6.210, 106.810)
            setHideDistance(viewer, optIn = true, subscriptionStatus = "premium_active")
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val posts = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray
                // Same created_at DESC ordering as the non-hiding happy path …
                posts.map { (it as JsonObject)["id"]!!.jsonPrimitive.content } shouldBe
                    listOf(p3.toString(), p2.toString(), p1.toString())
                // … only the distance number is gone.
                posts.map { it.jsonObject }.forEach { it.containsKey("distanceM") shouldBe false }
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "hide-distance — self arm: a shadow-banned, effectively-hiding viewer sees their OWN post with distanceM omitted" {
        val (viewer, vt) = seedUser()
        try {
            val p = seedPost(viewer, -6.201, 106.801)
            // Viewer is shadow-banned (self-arm visibility) AND effectively hiding.
            setHideDistance(viewer, optIn = true, subscriptionStatus = "premium_active", shadowBanned = true)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                // Own post still appears (self arm), but with no distance number (author==viewer).
                item.containsKey("distanceM") shouldBe false
            }
        } finally {
            cleanup(viewer)
        }
    }

    "hide-distance — a sub-5km post (both off) returns the 5km floor" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            // ~15 m away — well under the 5km floor.
            val p = seedPost(author, -6.2001, 106.8001)
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                resp.status shouldBe HttpStatusCode.OK
                val item =
                    Json.parseToJsonElement(resp.bodyAsText())
                        .jsonObject["posts"]!!.jsonArray
                        .first { (it as JsonObject)["id"]!!.jsonPrimitive.content == p.toString() }
                        .jsonObject
                item["distanceM"]!!.jsonPrimitive.content.toDouble() shouldBe 5000.0
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "distanceM — whole kilometres with a 5km floor (timeline-display-only-location)" {
        val (viewer, vt) = seedUser()
        val (author, _) = seedUser()
        try {
            // Due north of the viewer, measured from the centre of the post's cell
            // (nearby-approximate-post-position): about 1.1, 6.6 and 7.7 km. The last post itself is
            // 7.4 km away, which would round to 7.
            val expected =
                mapOf(
                    seedPost(author, -6.2 + 0.0109, 106.8).toString() to 5000.0,
                    seedPost(author, -6.2 + 0.0649, 106.8).toString() to 7000.0,
                    seedPost(author, -6.2 + 0.0669, 106.8).toString() to 8000.0,
                )
            withTimeline {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/timeline/nearby?lat=-6.2&lng=106.8&radius_m=20000") {
                            header(HttpHeaders.Authorization, "Bearer $vt")
                        }
                val posts = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["posts"]!!.jsonArray.map { it.jsonObject }
                posts.associate {
                    it["id"]!!.jsonPrimitive.content to it["distanceM"]!!.jsonPrimitive.content.toDouble()
                } shouldBe expected
            }
        } finally {
            cleanup(viewer, author)
        }
    }

    "a query that reaches its time limit gives the normal server error, without the position" {
        val (viewer, vt) = seedUser()
        val logger = LoggerFactory.getLogger("id.nearyou.app.Application") as Logger
        val logged = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(logged)
        val path = "/api/v1/timeline/nearby?lat=-6.1987&lng=106.8123&radius_m=20000"
        try {
            withTimeline {
                // The lock keeps the query waiting until its limit of 5 seconds. The server ends this session after 9 s,
                // so a limit that is lost, or raised to the 10 s from which staging logs slow statements, fails the test.
                TestDb.migratorConnection().use { blocker ->
                    blocker.autoCommit = false
                    blocker.createStatement().use {
                        it.execute("SET LOCAL lock_timeout = '5s'")
                        it.execute("SET LOCAL idle_in_transaction_session_timeout = '9s'")
                        it.execute("LOCK TABLE posts IN ACCESS EXCLUSIVE MODE")
                    }
                    val stopped = client.get(path) { header(HttpHeaders.Authorization, "Bearer $vt") }
                    stopped.status shouldBe HttpStatusCode.InternalServerError
                    stopped.bodyAsText() shouldBe """{"error":{"code":"internal_error","message":"Internal server error"}}"""
                    blocker.rollback()
                }
                client.get(path) { header(HttpHeaders.Authorization, "Bearer $vt") }.status shouldBe HttpStatusCode.OK
            }
            val text = logged.list.joinToString("\n") { it.formattedMessage + "\n" + ThrowableProxyUtil.asString(it.throwableProxy) }
            text shouldContain "canceling statement due to user request"
            text shouldNotContain "6.1987"
            text shouldNotContain "106.8123"
        } finally {
            logger.detachAppender(logged)
            cleanup(viewer)
        }
    }
})
