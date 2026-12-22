package id.nearyou.app.chat

import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.StubRemoteConfig
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.infra.supabase.realtime.NoopChatRealtimeClient
import id.nearyou.app.moderation.TestModerationFixtures
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.user.JdbcUserProfileReader
import id.nearyou.app.user.UserProfileService
import id.nearyou.app.user.personCitySql
import id.nearyou.app.user.userProfileRoutes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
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
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * `chat-thread-header-menu`: `partner.location_city` on `GET /api/v1/conversations/{id}`. One test per scenario in
 * `chat-conversations` § "Partner city on the by-id read" and the one this change adds to § "Get-conversation-by-id
 * endpoint", plus the shape check of the shared [personCitySql] fragment.
 */
@Tags("database")
class ChatThreadPartnerRouteTest : StringSpec({

    val dataSource = autoClose(TestDb.runtimePool())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-chat-partner-city")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val repository = ChatRepository(dataSource)
    val service =
        ChatService(
            repository = repository,
            notifications = NoopUnreadEmitter,
            dispatcher = NoopNotificationDispatcher(),
            rateLimiter = InMemoryRateLimiter(),
            remoteConfig = StubRemoteConfig(),
            textModerator = TestModerationFixtures.ALLOW_ONLY_MODERATOR,
            moderationQueue = TestModerationFixtures.SHARED_QUEUE_REPO,
        )
    val profiles = UserProfileService(JdbcUserProfileReader(dataSource))
    val contentGuard = ContentLengthGuard(mapOf(CHAT_CONTENT_KEY to 2000))
    val t0 = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)

    data class Seeded(val id: UUID, val token: String)

    fun seedUser(
        subscriptionStatus: String = "free",
        privateOptIn: Boolean = false,
        privacyFlipAt: Instant? = null,
        shadowBanned: Boolean = false,
        deleted: Boolean = false,
    ): Seeded {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (
                    id, username, display_name, date_of_birth, invite_code_prefix, subscription_status,
                    private_profile_opt_in, privacy_flip_scheduled_at, is_shadow_banned, deleted_at
                ) VALUES (?, ?, 'City Tester', ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "cc_$short")
                ps.setDate(3, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(4, "c${short.take(7)}")
                ps.setString(5, subscriptionStatus)
                ps.setBoolean(6, privateOptIn)
                ps.setTimestamp(7, privacyFlipAt?.let(Timestamp::from))
                ps.setBoolean(8, shadowBanned)
                ps.setTimestamp(9, if (deleted) Timestamp.from(Instant.now()) else null)
                ps.executeUpdate()
            }
        }
        return Seeded(id, jwtIssuer.issueAccessToken(id, tokenVersion = 0))
    }

    // A post at deep-ocean coordinates (no kabupaten polygon, far from the timeline suites' seeds) with an explicit
    // city, which the V11 trigger keeps, as UserProfileRoutesTest seeds them.
    fun seedPost(
        author: UUID,
        createdAt: Instant,
        city: String?,
        autoHidden: Boolean = false,
        id: UUID = UUID.randomUUID(),
    ): UUID {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location, city_name,
                                   is_auto_hidden, created_at)
                VALUES (?, ?, 'city post', ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                        ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, author)
                ps.setString(3, city)
                ps.setBoolean(4, autoHidden)
                ps.setTimestamp(5, Timestamp.from(createdAt))
                ps.executeUpdate()
            }
        }
        return id
    }

    fun insertPair(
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
    ) = insertPair("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, followee)

    fun block(
        blocker: UUID,
        blocked: UUID,
    ) = insertPair("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", blocker, blocked)

    fun unblock(
        blocker: UUID,
        blocked: UUID,
    ) = insertPair("DELETE FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?", blocker, blocked)

    fun conv(
        a: UUID,
        b: UUID,
    ): UUID = repository.findOrCreate1to1(a, b).conversation.id

    fun visiblePostCount(author: UUID): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM visible_posts WHERE author_id = ?").use { ps ->
                ps.setObject(1, author)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    // posts.author_id is ON DELETE RESTRICT, so posts go first; follows, blocks and participants cascade from users,
    // conversations are deleted explicitly.
    fun cleanup(vararg seeded: Seeded) {
        dataSource.connection.use { conn ->
            val ids = conn.createArrayOf("uuid", seeded.map { it.id }.toTypedArray())
            conn.prepareStatement("DELETE FROM posts WHERE author_id = ANY(?)").use { ps ->
                ps.setArray(1, ids)
                ps.executeUpdate()
            }
            conn.prepareStatement(
                "DELETE FROM conversations c WHERE EXISTS (SELECT 1 FROM conversation_participants cp " +
                    "WHERE cp.conversation_id = c.id AND cp.user_id = ANY(?))",
            ).use { ps ->
                ps.setArray(1, ids)
                ps.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM users WHERE id = ANY(?)").use { ps ->
                ps.setArray(1, ids)
                ps.executeUpdate()
            }
        }
    }

    suspend fun withApp(test: suspend ApplicationTestBuilder.() -> Unit) {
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
                chatRoutes(service, contentGuard, NoopChatRealtimeClient())
                userProfileRoutes(profiles)
            }
            test()
        }
    }

    suspend fun ApplicationTestBuilder.getAs(
        token: String,
        path: String,
    ): HttpResponse = client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }

    suspend fun ApplicationTestBuilder.partnerOf(
        viewer: Seeded,
        conversationId: UUID,
    ): JsonObject {
        val response = getAs(viewer.token, "/api/v1/conversations/$conversationId")
        response.status shouldBe HttpStatusCode.OK
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject["partner"]!!.jsonObject
    }

    fun JsonObject.city(): String? = this["location_city"]?.jsonPrimitive?.content

    // Postgres orders uuid as unsigned bytes; java.util.UUID.compareTo is signed.
    fun unsignedLess(
        a: UUID,
        b: UUID,
    ): Boolean {
        val high = java.lang.Long.compareUnsigned(a.mostSignificantBits, b.mostSignificantBits)
        return if (high != 0) high < 0 else java.lang.Long.compareUnsigned(a.leastSignificantBits, b.leastSignificantBits) < 0
    }

    "The city is the partner's newest visible post's city" {
        val a = seedUser()
        val b = seedUser()
        val tie = seedUser()
        try {
            seedPost(b.id, t0, city = "Bandung")
            seedPost(b.id, t0.plusSeconds(10), city = "Jakarta Selatan")
            // A newer auto-hidden post is not in visible_posts, so it never becomes the city.
            seedPost(b.id, t0.plusSeconds(20), city = "Kota Tersembunyi", autoHidden = true)
            // Two posts at the same instant: the higher id in Postgres's unsigned uuid order wins.
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            val (low, high) = if (unsignedLess(first, second)) first to second else second to first
            seedPost(tie.id, t0, city = "Kota Rendah", id = low)
            seedPost(tie.id, t0, city = "Kota Tinggi", id = high)
            val x = conv(a.id, b.id)
            val y = conv(a.id, tie.id)
            withApp {
                partnerOf(a, x).city() shouldBe "Jakarta Selatan"
                partnerOf(a, y).city() shouldBe "Kota Tinggi"
            }
        } finally {
            cleanup(a, b, tie)
        }
    }

    "No city key without a city" {
        val a = seedUser()
        val neverPosted = seedUser()
        val nullCity = seedUser()
        val emptyCity = seedUser()
        try {
            seedPost(nullCity.id, t0, city = null)
            seedPost(emptyCity.id, t0, city = "")
            val conversations = listOf(neverPosted, nullCity, emptyCity).map { conv(a.id, it.id) }
            withApp {
                conversations.forEach { id ->
                    withClue("conversation $id") { partnerOf(a, id).containsKey("location_city") shouldBe false }
                }
            }
        } finally {
            cleanup(a, neverPosted, nullCity, emptyCity)
        }
    }

    "A private partner's city shows only to a follower" {
        val a = seedUser()
        val c = seedUser()
        val b = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        follow(c.id, b.id)
        try {
            seedPost(b.id, t0, city = "Surabaya")
            val x = conv(a.id, b.id)
            val y = conv(c.id, b.id)
            withApp {
                partnerOf(a, x).containsKey("location_city") shouldBe false
                partnerOf(c, y).city() shouldBe "Surabaya"
            }
        } finally {
            cleanup(a, c, b)
        }
    }

    "A block in either direction hides the city but not the conversation" {
        val a = seedUser()
        val b = seedUser()
        try {
            seedPost(b.id, t0, city = "Medan")
            val x = conv(a.id, b.id)
            withApp {
                partnerOf(a, x).city() shouldBe "Medan"
                block(a.id, b.id)
                withClue("A blocked B") { partnerOf(a, x).containsKey("location_city") shouldBe false }
                unblock(a.id, b.id)
                block(b.id, a.id)
                withClue("B blocked A") { partnerOf(a, x).containsKey("location_city") shouldBe false }
            }
        } finally {
            cleanup(a, b)
        }
    }

    "A shadow-banned partner has no city" {
        val a = seedUser()
        val b = seedUser(shadowBanned = true)
        try {
            seedPost(b.id, t0, city = "Makassar")
            val x = conv(a.id, b.id)
            withApp {
                val partner = partnerOf(a, x)
                partner["username"]!!.jsonPrimitive.content shouldBe "akun_dihapus"
                partner.containsKey("location_city") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "A deleted partner has no city" {
        val a = seedUser()
        val b = seedUser()
        try {
            seedPost(b.id, t0, city = "Denpasar")
            val x = conv(a.id, b.id)
            dataSource.connection.use { conn ->
                conn.prepareStatement("UPDATE users SET deleted_at = NOW() WHERE id = ?").use { ps ->
                    ps.setObject(1, b.id)
                    ps.executeUpdate()
                }
            }
            // The precondition that makes this test mean something: a deleted author's post stays in visible_posts.
            visiblePostCount(b.id) shouldBe 1
            withApp {
                val partner = partnerOf(a, x)
                partner["username"]!!.jsonPrimitive.content shouldBe "akun_dihapus"
                partner.containsKey("location_city") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "The list never carries the city" {
        val a = seedUser()
        val b = seedUser()
        try {
            seedPost(b.id, t0, city = "Yogyakarta")
            val x = conv(a.id, b.id)
            withApp {
                partnerOf(a, x).city() shouldBe "Yogyakarta"
                val rows =
                    Json.parseToJsonElement(getAs(a.token, "/api/v1/conversations").bodyAsText())
                        .jsonObject["conversations"]!!.jsonArray
                val row = rows.single { it.jsonObject["conversation"]!!.jsonObject["id"]!!.jsonPrimitive.content == "$x" }
                row.jsonObject["partner"]!!.jsonObject.containsKey("location_city") shouldBe false
            }
        } finally {
            cleanup(a, b)
        }
    }

    "The chat read and the profile read agree" {
        val follower = seedUser()
        val public = seedUser()
        val private = seedUser(subscriptionStatus = "premium_active", privateOptIn = true)
        val grace = seedUser(privateOptIn = true, privacyFlipAt = Instant.now().plus(1, ChronoUnit.DAYS))
        val lapsed = seedUser(privateOptIn = true)
        val stranger = seedUser()
        val banned = seedUser(shadowBanned = true)
        follow(follower.id, private.id)
        try {
            listOf(public, private, grace, lapsed).forEach { seedPost(it.id, t0, city = "Bogor") }

            data class Case(val name: String, val viewer: Seeded, val target: Seeded)
            val cases =
                listOf(
                    Case("public", stranger, public),
                    Case("private, not followed", stranger, private),
                    Case("private, followed", follower, private),
                    Case("grace window, not followed", stranger, grace),
                    Case("opt-in left from a lapsed Premium", stranger, lapsed),
                    Case("shadow-banned viewer", banned, public),
                )
            withApp {
                cases.forEach { case ->
                    withClue(case.name) {
                        val chat = partnerOf(case.viewer, conv(case.viewer.id, case.target.id)).city()
                        val profileResponse = getAs(case.viewer.token, "/api/v1/users/${case.target.id}")
                        profileResponse.status shouldBe HttpStatusCode.OK
                        val profile =
                            Json.parseToJsonElement(profileResponse.bodyAsText()).jsonObject["locationCity"]
                                ?.jsonPrimitive?.content
                        chat shouldBe profile
                    }
                }
                // Spot-check the expected side so "both absent" cannot hide a broken rule.
                partnerOf(stranger, conv(stranger.id, public.id)).city() shouldBe "Bogor"
                partnerOf(stranger, conv(stranger.id, private.id)).city() shouldBe null
                partnerOf(follower, conv(follower.id, private.id)).city() shouldBe "Bogor"
                partnerOf(stranger, conv(stranger.id, grace.id)).city() shouldBe null
                partnerOf(stranger, conv(stranger.id, lapsed.id)).city() shouldBe "Bogor"
                partnerOf(banned, conv(banned.id, public.id)).city() shouldBe "Bogor"
            }
        } finally {
            cleanup(follower, public, private, grace, lapsed, stranger, banned)
        }
    }

    "A block hides the city where the profile is gone" {
        val a = seedUser()
        val b = seedUser()
        try {
            seedPost(b.id, t0, city = "Malang")
            val x = conv(a.id, b.id)
            withApp {
                for ((blocker, blocked) in listOf(a.id to b.id, b.id to a.id)) {
                    block(blocker, blocked)
                    withClue("block $blocker -> $blocked") {
                        getAs(a.token, "/api/v1/users/${b.id}").status shouldBe HttpStatusCode.NotFound
                        partnerOf(a, x).containsKey("location_city") shouldBe false
                    }
                    unblock(blocker, blocked)
                }
            }
        } finally {
            cleanup(a, b)
        }
    }

    "The by-id read carries the partner city" {
        val a = seedUser()
        val b = seedUser()
        try {
            seedPost(b.id, t0, city = "Bandung")
            val x = conv(a.id, b.id)
            withApp {
                val byId = Json.parseToJsonElement(getAs(a.token, "/api/v1/conversations/$x").bodyAsText()).jsonObject
                val row =
                    Json.parseToJsonElement(getAs(a.token, "/api/v1/conversations").bodyAsText())
                        .jsonObject["conversations"]!!.jsonArray
                        .single { it.jsonObject["conversation"]!!.jsonObject["id"]!!.jsonPrimitive.content == "$x" }
                        .jsonObject
                byId["partner"]!!.jsonObject.city() shouldBe "Bandung"
                // Every other field equals the list row.
                val partnerWithoutCity = JsonObject(byId["partner"]!!.jsonObject - "location_city")
                JsonObject(byId + ("partner" to partnerWithoutCity)) shouldBe row
            }
        } finally {
            cleanup(a, b)
        }
    }

    "personCitySql accepts only a placeholder or a qualified column" {
        personCitySql("vu.id", "?")
        personCitySql("conv.partner_id", "conv.viewer_id")
        listOf("id", "vu.id; DROP TABLE users", "'x'", "vu.id OR TRUE", "VU.ID", "").forEach { bad ->
            withClue(bad) {
                shouldThrow<IllegalArgumentException> { personCitySql(bad, "?") }
                shouldThrow<IllegalArgumentException> { personCitySql("vu.id", bad) }
            }
        }
    }
})
