package id.nearyou.app.guest

import com.auth0.jwt.JWT
import id.nearyou.app.auth.configureGuestJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.AppJson
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.repo.GuestPostRow
import id.nearyou.app.timeline.TimelineReadRateLimiter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Cap, wire shape and parameter handling over a fake repository; eligibility is `JdbcPostsGuestRepositoryTest`. */
class GuestTimelineRoutesTest : StringSpec({
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-guest-feed")
    val issuer = JwtIssuer(keys)
    val fullPage = List(10) { guestRow(content = "post $it") }

    class App(private val builder: ApplicationTestBuilder) {
        var reads = 0
        var limit = 0

        suspend fun read(
            token: String,
            query: String = "",
        ): JsonObject {
            val resp =
                builder.client.get("/api/v1/guest/timeline/global$query") {
                    header(HttpHeaders.Authorization, "Guest $token")
                }
            resp.status shouldBe HttpStatusCode.OK
            return Json.parseToJsonElement(resp.bodyAsText()).jsonObject
        }
    }

    suspend fun withFeed(
        rows: List<GuestPostRow> = fullPage,
        limiter: RateLimiter = RecordingRateLimiter(),
        block: suspend App.() -> Unit,
    ) = testApplication {
        val app = App(this)
        application {
            install(ContentNegotiation) { json(AppJson) }
            install(Authentication) { configureGuestJwt(keys) }
            guestTimelineRoutes(
                GuestTimelineService({
                    app.reads++
                    app.limit = it
                    rows
                }),
                TimelineReadRateLimiter(limiter),
            )
        }
        app.block()
    }

    "a plain post has exactly the guest keys" {
        withFeed(rows = listOf(guestRow(cityName = null))) {
            val body = read(issuer.issueGuestToken())
            body.keys shouldBe setOf("posts")
            val post = body["posts"]!!.jsonArray.single().jsonObject
            post.keys shouldBe
                setOf(
                    "id",
                    "authorUsername",
                    "authorDisplayName",
                    "authorIsPremium",
                    "content",
                    "city_name",
                    "createdAt",
                    "reply_count",
                    "like_count",
                )
            post["city_name"].toString() shouldBe "\"\""
            post["createdAt"].toString() shouldBe "\"2026-12-15T03:00:00Z\""
            post["reply_count"].toString() shouldBe "2"
            post["like_count"].toString() shouldBe "0"
        }
    }

    "an edited post also has editedAt" {
        withFeed(rows = listOf(guestRow(editedAt = Instant.parse("2026-12-15T04:00:00Z")))) {
            val post = read(issuer.issueGuestToken())["posts"]!!.jsonArray.single().jsonObject
            post["editedAt"].toString() shouldBe "\"2026-12-15T04:00:00Z\""
        }
    }

    "a cursor and other parameters change nothing" {
        withFeed {
            val token = issuer.issueGuestToken()
            // First, so that this read fills the page every guest gets.
            val withParameters = read(token, query = "?cursor=eyJjIjoiMjAyNi0xMi0xNVQwMzowMDowMFoifQ&limit=100")
            limit shouldBe 10
            withParameters shouldBe read(token)
        }
    }

    "no eligible post: an empty list, no upsell, one slot" {
        val limiter = RecordingRateLimiter()
        withFeed(rows = emptyList(), limiter = limiter) {
            read(issuer.issueGuestToken()).toString() shouldBe """{"posts":[]}"""
            limiter.acquired shouldHaveSize 1
        }
    }

    "a full page takes ten slots in the guest bucket and touches no signed-in bucket" {
        val limiter = RecordingRateLimiter()
        withFeed(limiter = limiter) {
            val token = issuer.issueGuestToken()
            read(token).keys shouldBe setOf("posts")
            limiter.acquired.toList() shouldBe List(10) { "{scope:rate_timeline_rolling_guest}:{jti:${JWT.decode(token).id}}" }
        }
    }

    "the fourth full page in an hour is refused, and another token is not affected" {
        withFeed {
            val token = issuer.issueGuestToken()
            repeat(3) { read(token)["posts"]!!.jsonArray shouldHaveSize 10 }
            read(token).toString() shouldBe """{"posts":[],"upsell":{"hard":true}}"""
            read(issuer.issueGuestToken())["posts"]!!.jsonArray shouldHaveSize 10
        }
    }

    "a token at its cap gets the upsell and the feed is not read" {
        val token = issuer.issueGuestToken()
        val limiter = RecordingRateLimiter()
        val key = TimelineReadRateLimiter.guestRollingKey(UUID.fromString(JWT.decode(token).id))
        repeat(30) { limiter.tryAcquireByKey(key, 30, Duration.ofHours(1)) }
        withFeed(limiter = limiter) {
            read(token).toString() shouldBe """{"posts":[],"upsell":{"hard":true}}"""
            reads shouldBe 0
        }
    }

    "without Redis every read is admitted" {
        withFeed(limiter = NoOpRateLimiter()) {
            val token = issuer.issueGuestToken()
            repeat(5) { read(token)["posts"]!!.jsonArray shouldHaveSize 10 }
        }
    }
})
