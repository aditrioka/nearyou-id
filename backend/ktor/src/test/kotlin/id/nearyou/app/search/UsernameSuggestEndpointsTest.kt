package id.nearyou.app.search

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.config.RemoteConfig
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.repo.JdbcSearchRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.data.repository.SearchRepository
import id.nearyou.data.repository.UsernameSuggestion
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeBetween
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.sql.Date
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientCN

/**
 * `GET /api/v1/search/usernames` (`search-username-typeahead`, `premium-search` spec § "Username suggestion …"
 * requirements) end-to-end through route → service → limiter → `JdbcSearchRepository` on real Postgres.
 *
 * Every seeded username starts with a per-test random base, so the trigram/prefix matches never see another
 * spec's users. A counting repository wrapper proves "no DB query"; the in-memory limiter's `remaining` after
 * one acquire proves "no slot consumed".
 */
@Tags("database")
class UsernameSuggestEndpointsTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-username-suggest")
    val jwtIssuer = JwtIssuer(keys)
    val authUsers = JdbcUserRepository(dataSource)
    val seeded = mutableListOf<UUID>()

    /** A random lowercase base, unique per call, so a prefix only ever matches this test's users. */
    fun base(): String = (1..6).map { ('a'..'z').random() }.joinToString("")

    fun seedUser(
        username: String,
        subscriptionStatus: String = "free",
        privateProfile: Boolean = false,
        shadowBanned: Boolean = false,
        deleted: Boolean = false,
        privacyFlipAt: Instant? = null,
    ): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (
                    id, username, display_name, date_of_birth, invite_code_prefix, subscription_status,
                    private_profile_opt_in, is_shadow_banned, privacy_flip_scheduled_at, deleted_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, username)
                ps.setString(3, "Nama $username")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "u${short.take(7)}")
                ps.setString(6, subscriptionStatus)
                ps.setBoolean(7, privateProfile)
                ps.setBoolean(8, shadowBanned)
                ps.setTimestamp(9, privacyFlipAt?.let(Timestamp::from))
                ps.setTimestamp(10, if (deleted) Timestamp.from(Instant.now()) else null)
                ps.executeUpdate()
            }
        }
        seeded += id
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun viewer(status: String = "premium_active"): Pair<UUID, String> = seedUser("v${base()}viewer", subscriptionStatus = status)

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

    fun block(
        blocker: UUID,
        blocked: UUID,
    ) = exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?) ON CONFLICT DO NOTHING", blocker, blocked)

    fun follow(
        follower: UUID,
        followee: UUID,
    ) = exec("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?) ON CONFLICT DO NOTHING", follower, followee)

    afterEach {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                seeded.forEach {
                    st.executeUpdate("DELETE FROM user_blocks WHERE blocker_id = '$it' OR blocked_id = '$it'")
                    st.executeUpdate("DELETE FROM follows WHERE follower_id = '$it' OR followee_id = '$it'")
                    st.executeUpdate("DELETE FROM users WHERE id = '$it'")
                }
            }
        }
        seeded.clear()
    }

    /** Counts `suggestUsernames` calls and records the prefix the service passed down. */
    class CountingRepo(
        private val delegate: SearchRepository,
    ) : SearchRepository by delegate {
        val calls = AtomicInteger()
        val prefixes = mutableListOf<String>()

        override fun suggestUsernames(
            viewerId: UUID,
            prefix: String,
        ): List<UsernameSuggestion> {
            calls.incrementAndGet()
            prefixes += prefix
            return delegate.suggestUsernames(viewerId, prefix)
        }
    }

    class Harness(
        val repo: CountingRepo,
        val searchLimiter: SearchRateLimiter,
        val suggestLimiter: SearchRateLimiter,
    )

    suspend fun withService(
        searchEnabled: Boolean? = null,
        block: suspend ApplicationTestBuilder.(Harness) -> Unit,
    ) {
        // One backing limiter for both buckets, as in production (Application.kt wraps the same RateLimiter).
        val backing: RateLimiter = InMemoryRateLimiter()
        val harness =
            Harness(
                repo = CountingRepo(JdbcSearchRepository(dataSource)),
                searchLimiter = SearchRateLimiter(rateLimiter = backing),
                suggestLimiter = SearchRateLimiter.usernameSuggest(backing),
            )
        val remoteConfig =
            object : RemoteConfig {
                override fun getLong(key: String): Long? = null

                override fun getBoolean(key: String): Boolean? = if (key == SearchService.SEARCH_ENABLED_KEY) searchEnabled else null
            }
        val service =
            SearchService(
                repository = harness.repo,
                rateLimiter = harness.searchLimiter,
                remoteConfig = remoteConfig,
                suggestRateLimiter = harness.suggestLimiter,
            )
        testApplication {
            application {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                install(Authentication) { configureUserJwt(keys, authUsers, Instant::now) }
                searchRoutes(service)
            }
            block(harness)
        }
    }

    suspend fun ApplicationTestBuilder.call(
        path: String,
        token: String?,
        q: String,
    ): HttpResponse =
        createClient { install(ClientCN) { json() } }
            .get("$path?q=${URLEncoder.encode(q, StandardCharsets.UTF_8)}") {
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
            }

    suspend fun ApplicationTestBuilder.suggest(
        token: String?,
        q: String,
    ): HttpResponse = call("/api/v1/search/usernames", token, q)

    fun users(r: String): List<JsonObject> = Json.parseToJsonElement(r).jsonObject["users"]!!.jsonArray.map { it.jsonObject }

    fun usernames(r: String): List<String> = users(r).map { it["username"]!!.jsonPrimitive.content }

    fun error(r: String): String = Json.parseToJsonElement(r).jsonObject["error"]!!.jsonPrimitive.content

    /** `remaining` after one acquire == cap - 1 proves no earlier slot was consumed. */
    fun SearchRateLimiter.untouchedFor(user: UUID): Boolean = (tryAcquire(user) as SearchRateLimiter.Outcome.Allowed).remaining == cap - 1

    // ---- Requirement: Username suggestion endpoint returns up to five matching users ----

    "prefix matches are returned ranked first, with every wire field" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_kopi")
        seedUser("${p}nda.r")
        seedUser("k${p}_x") // fuzzy only (similarity > 0.3, not a prefix)
        withService { _ ->
            val r = suggest(tok, p)
            r.status shouldBe HttpStatusCode.OK
            val body = r.bodyAsText()
            val names = usernames(body)
            names shouldHaveSize 3
            names.take(2) shouldContainExactlyInAnyOrder listOf("${p}_kopi", "${p}nda.r")
            names[2] shouldBe "k${p}_x"
            users(body).forEach { u ->
                u.keys shouldBe setOf("user_id", "username", "display_name", "is_premium")
                UUID.fromString(u["user_id"]!!.jsonPrimitive.content)
            }
            users(body).first { it["username"]!!.jsonPrimitive.content == "${p}_kopi" }["display_name"]!!
                .jsonPrimitive.content shouldBe "Nama ${p}_kopi"
        }
    }

    "a prefix match outranks a non-prefix match with a higher similarity" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}0123456789") // prefix, similarity ~0.33
        seedUser("x$p") // not a prefix, similarity ~0.50: similarity alone would rank it first
        withService { _ ->
            usernames(suggest(tok, p).bodyAsText()) shouldBe listOf("${p}0123456789", "x$p")
        }
    }

    "a fuzzy match is returned via pg_trgm" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}ioka")
        withService { _ ->
            usernames(suggest(tok, "${p}ioak").bodyAsText()) shouldBe listOf("${p}ioka")
        }
    }

    "at most five users are returned" {
        val p = base()
        val (_, tok) = viewer()
        (1..7).forEach { seedUser("${p}_$it") }
        withService { _ -> usernames(suggest(tok, p).bodyAsText()) shouldHaveSize 5 }
    }

    "underscore in the prefix is literal, not a LIKE wildcard" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_cd")
        // An unescaped `_` would make this a prefix match; its long distinct tail keeps it under the trigram
        // threshold for the query, so it can only appear through a wildcard bug.
        seedUser("${p}xcdefghijklmnopqrstuvw")
        withService { _ ->
            usernames(suggest(tok, "${p}_c").bodyAsText()) shouldBe listOf("${p}_cd")
        }
    }

    "is_premium reflects premium_active only" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_a", subscriptionStatus = "premium_active")
        seedUser("${p}_b", subscriptionStatus = "premium_billing_retry")
        seedUser("${p}_c", subscriptionStatus = "free")
        withService { _ ->
            val premium =
                users(suggest(tok, p).bodyAsText())
                    .associate { it["username"]!!.jsonPrimitive.content to it["is_premium"]!!.jsonPrimitive.boolean }
            premium shouldBe mapOf("${p}_a" to true, "${p}_b" to false, "${p}_c" to false)
        }
    }

    "guest receives 401" {
        withService { h ->
            suggest(null, "abc").status shouldBe HttpStatusCode.Unauthorized
            h.repo.calls.get() shouldBe 0
        }
    }

    // ---- Requirement: … honour shadow-ban, block and private-profile rules ----

    "the viewer's own row is never returned, for a normal or a shadow-banned viewer" {
        // Returning self to normal viewers only would make typing your own handle a shadow-ban check.
        for (banned in listOf(false, true)) {
            val p = base()
            val (_, tok) = seedUser("${p}_me", subscriptionStatus = "premium_active", shadowBanned = banned)
            seedUser("${p}_other")
            withService { _ -> usernames(suggest(tok, p).bodyAsText()) shouldBe listOf("${p}_other") }
        }
    }

    "shadow-banned and deleted users never appear" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_ok")
        seedUser("${p}_shadow", shadowBanned = true)
        seedUser("${p}_gone", deleted = true)
        withService { _ -> usernames(suggest(tok, p).bodyAsText()) shouldBe listOf("${p}_ok") }
    }

    "blocks exclude in both directions" {
        val p = base()
        val (v, tok) = viewer()
        val (a, _) = seedUser("${p}_a")
        val (b, _) = seedUser("${p}_b")
        seedUser("${p}_c")
        block(v, a)
        block(b, v)
        withService { _ -> usernames(suggest(tok, p).bodyAsText()) shouldBe listOf("${p}_c") }
    }

    "a private profile appears only to followers (Premium opt-in and the 72 h grace)" {
        val p = base()
        val (_, strangerTok) = viewer()
        val (fan, fanTok) = viewer()
        val (priv, _) = seedUser("${p}_priv", subscriptionStatus = "premium_active", privateProfile = true)
        val (grace, _) = seedUser("${p}_grace", privacyFlipAt = Instant.now().plus(Duration.ofHours(48)))
        follow(fan, priv)
        follow(fan, grace)
        withService { _ ->
            usernames(suggest(strangerTok, p).bodyAsText()).shouldBeEmpty()
            usernames(suggest(fanTok, p).bodyAsText()) shouldContainExactlyInAnyOrder listOf("${p}_priv", "${p}_grace")
        }
    }

    "a stale Free opt-in does not hide the user" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_stale", subscriptionStatus = "free", privateProfile = true)
        withService { _ -> usernames(suggest(tok, p).bodyAsText()) shouldBe listOf("${p}_stale") }
    }

    // ---- Requirement: … query guard, gates and order ----

    "normalization accepts an @-prefixed mixed-case query" {
        val p = base()
        val (_, tok) = viewer()
        seedUser("${p}_x")
        withService { h ->
            usernames(suggest(tok, "  @${p.uppercase()} ").bodyAsText()) shouldBe listOf("${p}_x")
            h.repo.prefixes shouldBe listOf(p)
        }
    }

    "non-username queries are rejected before Redis and the DB" {
        val (v, tok) = viewer()
        withService { h ->
            listOf("", "a", "ab cd", "a".repeat(61), "ab☕", "@@ab").forEach { q ->
                val r = suggest(tok, q)
                r.status shouldBe HttpStatusCode.BadRequest
                error(r.bodyAsText()) shouldBe "invalid_query"
            }
            h.repo.calls.get() shouldBe 0
            h.suggestLimiter.untouchedFor(v) shouldBe true
        }
    }

    "the 60-character boundary is accepted" {
        val (_, tok) = viewer()
        withService { _ -> suggest(tok, "a".repeat(60)).status shouldBe HttpStatusCode.OK }
    }

    "kill switch returns 503 without a slot or DB call" {
        val (v, tok) = viewer()
        withService(searchEnabled = false) { h ->
            val r = suggest(tok, "abc")
            r.status shouldBe HttpStatusCode.ServiceUnavailable
            error(r.bodyAsText()) shouldBe "search_disabled"
            h.repo.calls.get() shouldBe 0
            h.suggestLimiter.untouchedFor(v) shouldBe true
        }
    }

    "free viewer receives the Premium gate without a slot or DB call" {
        val (v, tok) = viewer(status = "free")
        withService { h ->
            val r = suggest(tok, "abc")
            r.status shouldBe HttpStatusCode.Forbidden
            val body = Json.parseToJsonElement(r.bodyAsText()).jsonObject
            body["error"]!!.jsonPrimitive.content shouldBe "premium_required"
            body["upsell"]!!.jsonPrimitive.boolean shouldBe true
            h.repo.calls.get() shouldBe 0
            h.suggestLimiter.untouchedFor(v) shouldBe true
        }
    }

    "gate order: the guard runs before the kill switch, the kill switch before Premium" {
        val (_, freeTok) = viewer(status = "free")
        val (_, premiumTok) = viewer()
        withService { _ -> suggest(freeTok, "a").status shouldBe HttpStatusCode.BadRequest }
        withService(searchEnabled = false) { h ->
            suggest(premiumTok, "a").status shouldBe HttpStatusCode.BadRequest
            suggest(freeTok, "abc").status shouldBe HttpStatusCode.ServiceUnavailable
            h.repo.calls.get() shouldBe 0
        }
    }

    "premium_billing_retry is admitted" {
        val (_, tok) = viewer(status = "premium_billing_retry")
        withService { _ -> suggest(tok, "abc").status shouldBe HttpStatusCode.OK }
    }

    // ---- Requirement: … own hourly rate limit of 300 per user ----

    "Redis key respects the canonical hash-tag form and the cap is 300 per hour" {
        val u = UUID.fromString("12345678-1234-1234-1234-123456789012")
        SearchRateLimiter.suggestKeyFor(u) shouldBe "{scope:rate_search_suggest}:{user:12345678-1234-1234-1234-123456789012}"
        val limiter = SearchRateLimiter.usernameSuggest()
        limiter.cap shouldBe 300
        limiter.window shouldBe Duration.ofHours(1)

        // The key the factory actually hands the backing (Redis) limiter, not just the helper's output.
        val keys = mutableListOf<String>()
        val backing = InMemoryRateLimiter()
        val recording =
            object : RateLimiter by backing {
                override fun tryAcquire(
                    userId: UUID,
                    key: String,
                    capacity: Int,
                    ttl: Duration,
                ): RateLimiter.Outcome {
                    keys += key
                    return backing.tryAcquire(userId, key, capacity, ttl)
                }
            }
        SearchRateLimiter.usernameSuggest(recording).tryAcquire(u)
        keys shouldBe listOf("{scope:rate_search_suggest}:{user:12345678-1234-1234-1234-123456789012}")
    }

    "the 301st request in an hour returns 429 with Retry-After" {
        val (v, tok) = viewer()
        withService { h ->
            suggest(tok, "abc").status shouldBe HttpStatusCode.OK // slot 1 over HTTP
            repeat(298) { h.suggestLimiter.tryAcquire(v) } // slots 2..299
            h.suggestLimiter.tryAcquire(v).shouldBeInstanceOf<SearchRateLimiter.Outcome.Allowed>() // slot 300
            val r = suggest(tok, "abc")
            r.status shouldBe HttpStatusCode.TooManyRequests
            error(r.bodyAsText()) shouldBe "rate_limited"
            r.headers[HttpHeaders.RetryAfter]!!.toLong().shouldBeBetween(1L, Duration.ofHours(1).seconds)
            h.repo.calls.get() shouldBe 1
        }
    }

    "suggestions and post search do not share a budget" {
        val (spentSuggest, spentSuggestTok) = viewer()
        val (spentSearch, spentSearchTok) = viewer()
        withService { h ->
            repeat(300) { h.suggestLimiter.tryAcquire(spentSuggest) }
            suggest(spentSuggestTok, "abc").status shouldBe HttpStatusCode.TooManyRequests
            call("/api/v1/search", spentSuggestTok, "abc").status shouldBe HttpStatusCode.OK

            repeat(60) { h.searchLimiter.tryAcquire(spentSearch) }
            call("/api/v1/search", spentSearchTok, "abc").status shouldBe HttpStatusCode.TooManyRequests
            suggest(spentSearchTok, "abc").status shouldBe HttpStatusCode.OK
        }
    }

    // ---- Requirement: … trigram threshold is pinned and index-backed ----

    "the 0.3 threshold pin holds at query time even when the session default differs" {
        val p = base()
        val (v, _) = viewer()
        seedUser("${p}ioka") // similarity with "${p}ioak" is ~0.5: matches at 0.3, not at 0.9
        val strict =
            HikariDataSource(
                hikariConfig().apply {
                    maximumPoolSize = 1
                    connectionInitSql = "SET pg_trgm.similarity_threshold = 0.9"
                },
            )
        try {
            // Control: without the repository's SET LOCAL, the 0.9 session value rejects the fuzzy pair.
            strict.connection.use { conn ->
                conn.prepareStatement("SELECT ? % ?").use { ps ->
                    ps.setString(1, "${p}ioka")
                    ps.setString(2, "${p}ioak")
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getBoolean(1) shouldBe false
                    }
                }
            }
            JdbcSearchRepository(strict).suggestUsernames(v, "${p}ioak").map { it.username } shouldContain "${p}ioka"
            // Same single pooled connection afterwards: the pin was transaction-scoped (SET LOCAL), so the
            // post search sharing the pool never inherits 0.3.
            strict.connection.use { conn ->
                conn.createStatement().use { st ->
                    st.executeQuery("SHOW pg_trgm.similarity_threshold").use { rs ->
                        rs.next()
                        rs.getString(1) shouldBe "0.9"
                    }
                }
            }
        } finally {
            strict.close()
        }
    }

    "the match predicate uses the username trigram index" {
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                val plan =
                    conn.createStatement().use { st ->
                        st.execute("SET LOCAL enable_seqscan = off")
                        st.execute("SET LOCAL enable_indexscan = off")
                        st.execute("SET LOCAL enable_indexonlyscan = off")
                        // The match predicate alone on the base table (#599/#631 lesson): through the view, the
                        // planner on a near-empty table prefers the partial users_subscription_idx that matches
                        // `deleted_at IS NULL`, which says nothing about whether the predicate is indexable.
                        st
                            .executeQuery(
                                "EXPLAIN SELECT id FROM users " +
                                    "WHERE (username LIKE 'abc\\_d%' ESCAPE '\\' OR username % 'abc_d')",
                            ).use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.joinToString("\n") }
                    }
                // Both OR arms are bitmap index scans on the trigram index (a BitmapOr).
                Regex("Bitmap Index Scan on users_username_trgm_idx").findAll(plan).count() shouldBe 2
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }
    }
})

private fun hikariConfig(): HikariConfig =
    HikariConfig().apply {
        jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
        username = System.getenv("DB_USER") ?: "postgres"
        password = System.getenv("DB_PASSWORD") ?: "postgres"
        maximumPoolSize = 2
        initializationFailTimeout = -1
    }

private fun hikari(): HikariDataSource = HikariDataSource(hikariConfig())
