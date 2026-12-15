package id.nearyou.app.guest

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.auth0.jwt.JWT
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.AppJson
import id.nearyou.app.common.rateLimitIpHash
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.redis.NoOpRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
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
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import ch.qos.logback.classic.Logger as LogbackLogger

private const val IP = "203.0.113.7"

class GuestSessionRoutesTest : StringSpec({
    val jwtIssuer = JwtIssuer(RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-guest-session"))
    val hourKey = GuestSessionRateLimiter.hourKey(rateLimitIpHash(IP))
    val dayKey = GuestSessionRateLimiter.dayKey(rateLimitIpHash(IP))

    suspend fun withRoute(
        limiter: RateLimiter,
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) = testApplication {
        application {
            install(ContentNegotiation) { json(AppJson) }
            guestSessionRoutes(jwtIssuer, GuestSessionRateLimiter(limiter))
        }
        block()
    }

    suspend fun ApplicationTestBuilder.session(
        ip: String = IP,
        body: String? = null,
    ): HttpResponse =
        client.post("/api/v1/guest/session") {
            header("CF-Connecting-IP", ip)
            body?.let {
                contentType(ContentType.Application.Json)
                setBody(it)
            }
        }

    fun RateLimiter.fill(
        key: String,
        slots: Int,
        window: Duration,
    ) = repeat(slots) { tryAcquireByKey(key, slots, window) }

    // The wait tells the tiers apart: a window of the wrong length passes every other assertion.
    suspend fun HttpResponse.shouldBeThrottled(retryAfter: LongRange = 1L..86_400L) {
        status shouldBe HttpStatusCode.TooManyRequests
        headers[HttpHeaders.RetryAfter]!!.toLong() shouldBeInRange retryAfter
        val body = bodyAsText()
        body shouldContain "\"code\":\"rate_limited\""
        body shouldNotContain "guest_token"
    }

    "issues a token without a header or body" {
        withRoute(InMemoryRateLimiter()) {
            val resp = client.post("/api/v1/guest/session")
            resp.status shouldBe HttpStatusCode.OK
            val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
            body.keys shouldBe setOf("guest_token", "expires_in")
            body["expires_in"]!!.jsonPrimitive.content shouldBe "86400"
            JWT.decode(body["guest_token"]!!.jsonPrimitive.content).getClaim("scope").asString() shouldBe "guest"
        }
    }

    // Negative guard for #714: an unverified fingerprint limits nobody (docs/05 tier 1c would stop the sixth).
    "a fingerprint or attestation payload in the body has no effect" {
        withRoute(InMemoryRateLimiter()) {
            repeat(6) {
                session(body = """{"device_fingerprint":"same","attestation":"none"}""").status shouldBe HttpStatusCode.OK
            }
        }
    }

    "a network gets 60 sessions an hour, and a blocked one never touches the global budget" {
        val limiter = RecordingRateLimiter()
        withRoute(limiter) {
            repeat(60) { session().status shouldBe HttpStatusCode.OK }
            limiter.acquired.clear()

            repeat(2) { session().shouldBeThrottled(retryAfter = 3_000L..3_600L) }
            limiter.acquired.toList() shouldBe listOf(hourKey, hourKey)
            limiter.released.shouldBeEmpty()

            session(ip = "203.0.113.8").status shouldBe HttpStatusCode.OK
        }
    }

    "a network gets 300 sessions in 24 hours even when the hourly bucket has room" {
        val limiter = RecordingRateLimiter()
        limiter.fill(dayKey, slots = 300, window = Duration.ofHours(24))
        withRoute(limiter) {
            session().shouldBeThrottled(retryAfter = 80_000L..86_400L)
            limiter.acquired shouldNotContain GuestSessionRateLimiter.GLOBAL_KEY
        }
    }

    "a service-wide block gives the network its slots back" {
        var now = Instant.parse("2026-12-15T03:00:00Z")
        val limiter = InMemoryRateLimiter(clock = { now })
        limiter.fill(hourKey, slots = 59, window = Duration.ofHours(1))
        limiter.fill(dayKey, slots = 299, window = Duration.ofHours(24))
        limiter.fill(GuestSessionRateLimiter.GLOBAL_KEY, slots = 10_000, window = Duration.ofMinutes(1))
        withRoute(limiter) {
            repeat(2) { session().shouldBeThrottled(retryAfter = 1L..60L) }
            // One slot is left in each per-IP bucket, so this passes only if both rejections returned theirs.
            now = now.plusSeconds(61)
            session().status shouldBe HttpStatusCode.OK
            session().shouldBeThrottled()
        }
    }

    "addresses in one IPv6 /64 share the bucket" {
        val limiter = InMemoryRateLimiter()
        withRoute(limiter) {
            repeat(60) { session(ip = "2001:db8:1:2::${it + 1}").status shouldBe HttpStatusCode.OK }
            session(ip = "2001:db8:1:2:ffff::1").shouldBeThrottled()
            session(ip = "2001:db8:1:3::1").status shouldBe HttpStatusCode.OK
        }
    }

    "keys are two-segment hash tags that carry the hashed address" {
        val limiter = RecordingRateLimiter()
        withRoute(limiter) { session() }
        val (hour, day, global) = limiter.acquired.toList()
        hour shouldMatch Regex("""\{scope:rate_guest_issue}:\{ip:[0-9a-f]{16}}""")
        day shouldMatch Regex("""\{scope:rate_guest_issue_sustained}:\{ip:[0-9a-f]{16}}""")
        global shouldBe "{scope:rate_guest_issue_global}:{global:1}"
    }

    "each rejection logs its tier and neither the address nor its hash" {
        val logger = LoggerFactory.getLogger(GuestSessionRateLimiter::class.java) as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            mapOf(
                "hour" to (hourKey to 60),
                "day" to (dayKey to 300),
                "global" to (GuestSessionRateLimiter.GLOBAL_KEY to 10_000),
            ).forEach { (tier, bucket) ->
                withClue(tier) {
                    appender.list.clear()
                    val limiter = InMemoryRateLimiter().apply { fill(bucket.first, bucket.second, Duration.ofHours(1)) }
                    withRoute(limiter) { session().shouldBeThrottled() }
                    val line = appender.list.single().formattedMessage
                    line shouldBe "event=guest_issue_throttled tier=$tier"
                }
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }

    "without Redis every request is admitted" {
        withRoute(NoOpRateLimiter()) {
            repeat(65) { session().status shouldBe HttpStatusCode.OK }
        }
    }
})
