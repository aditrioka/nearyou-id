package id.nearyou.app.infra.revenuecatapi

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ReferralEntitlementGranterTest : StringSpec({

    "NoOp granter is unconfigured and returns NotConfigured" {
        NoOpReferralEntitlementGranter.isConfigured() shouldBe false
        NoOpReferralEntitlementGranter.grant(GrantRequest("u", "premium", 1L, "d")) shouldBe GrantResult.NotConfigured
    }

    "factory returns NoOp when the key is null or blank" {
        referralEntitlementGranter(null) shouldBe NoOpReferralEntitlementGranter
        referralEntitlementGranter("") shouldBe NoOpReferralEntitlementGranter
        referralEntitlementGranter("   ") shouldBe NoOpReferralEntitlementGranter
    }

    "factory returns a configured live client when the key is present" {
        referralEntitlementGranter("sk_test").isConfigured() shouldBe true
    }

    "live client POSTs the v1 promotional endpoint with bearer + end_time_ms and maps 2xx to Dispatched" {
        var captured: HttpRequestData? = null
        val engine =
            MockEngine { request ->
                captured = request
                respond("{}", HttpStatusCode.OK)
            }
        val client = RevenueCatPromotionalGranter("sk_secret", engine)

        val result =
            client.grant(GrantRequest(appUserId = "user-123", entitlementId = "premium", endTimeMs = 999L, dedupKey = "t:invitee"))

        result shouldBe GrantResult.Dispatched
        captured!!.url.toString() shouldBe
            "https://api.revenuecat.com/v1/subscribers/user-123/entitlements/premium/promotional"
        captured!!.headers[HttpHeaders.Authorization] shouldBe "Bearer sk_secret"
        (captured!!.body as TextContent).text shouldContain "\"end_time_ms\":999"
    }

    "live client maps a non-2xx response to Failed, and creates no customer unless it is a 404" {
        val engine = MockEngine { respond("bad request", HttpStatusCode.BadRequest) }
        val client = RevenueCatPromotionalGranter("sk_secret", engine)

        client.grant(GrantRequest("u", "premium", 1L, "d")).shouldBeInstanceOf<GrantResult.Failed>()
        engine.requestHistory.map { it.method } shouldBe listOf(HttpMethod.Post)
    }

    "live client creates a customer RevenueCat does not know yet and repeats the grant once" {
        val calls = mutableListOf<HttpRequestData>()
        val engine =
            MockEngine { request ->
                calls += request
                // The customer exists from the moment it is read.
                if (calls.any { it.method == HttpMethod.Get }) {
                    respond("{}", HttpStatusCode.Created)
                } else {
                    respond(SUBSCRIBER_NOT_FOUND, HttpStatusCode.NotFound)
                }
            }

        RevenueCatPromotionalGranter("sk_secret", engine).grant(GrantRequest("user-123", "premium", 999L, "d")) shouldBe
            GrantResult.Dispatched

        val customer = "https://api.revenuecat.com/v1/subscribers/user-123"
        calls.map { "${it.method.value} ${it.url}" } shouldBe
            listOf(
                "POST $customer/entitlements/premium/promotional",
                "GET $customer",
                "POST $customer/entitlements/premium/promotional",
            )
        calls.forEach { it.headers[HttpHeaders.Authorization] shouldBe "Bearer sk_secret" }
        (calls.last().body as TextContent).text shouldContain "\"end_time_ms\":999"
    }

    "live client gives up after one repeat when the grant still answers 404" {
        val methods = mutableListOf<HttpMethod>()
        val engine =
            MockEngine { request ->
                methods += request.method
                if (request.method == HttpMethod.Get) {
                    respond("{}", HttpStatusCode.OK)
                } else {
                    respond(SUBSCRIBER_NOT_FOUND, HttpStatusCode.NotFound)
                }
            }

        RevenueCatPromotionalGranter("sk_secret", engine).grant(GrantRequest("u", "premium", 1L, "d")) shouldBe
            GrantResult.Failed("status=404")
        methods shouldBe listOf(HttpMethod.Post, HttpMethod.Get, HttpMethod.Post)
    }

    "live client does not repeat the grant when the customer cannot be created" {
        val methods = mutableListOf<HttpMethod>()
        val engine =
            MockEngine { request ->
                methods += request.method
                if (request.method == HttpMethod.Get) {
                    respond("{}", HttpStatusCode.InternalServerError)
                } else {
                    respond(SUBSCRIBER_NOT_FOUND, HttpStatusCode.NotFound)
                }
            }

        RevenueCatPromotionalGranter("sk_secret", engine).grant(GrantRequest("u", "premium", 1L, "d")) shouldBe
            GrantResult.Failed("status=404")
        methods shouldBe listOf(HttpMethod.Post, HttpMethod.Get)
    }

    "live client maps a thrown engine error to Failed and never throws" {
        val engine = MockEngine { throw RuntimeException("network down") }
        val client = RevenueCatPromotionalGranter("sk_secret", engine)

        client.grant(GrantRequest("u", "premium", 1L, "d")).shouldBeInstanceOf<GrantResult.Failed>()
    }

    "NoOp granter cannot tell whether an entitlement is active" {
        NoOpReferralEntitlementGranter.readEntitlement("u", "premium") shouldBe EntitlementAnswer.NotConfigured
    }

    "live client reads the customer with its key" {
        val engine = MockEngine { respond(customer(PREMIUM_ENDED), HttpStatusCode.OK) }
        RevenueCatPromotionalGranter("sk_secret", engine).readEntitlement("user-123", "premium")

        val request = engine.requestHistory.single()
        request.method shouldBe HttpMethod.Get
        request.url.toString() shouldBe "https://api.revenuecat.com/v1/subscribers/user-123"
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer sk_secret"
    }

    "live client maps RevenueCat's answer, compared with the time of the answer" {
        val active = EntitlementAnswer.Active(Instant.parse("2026-12-25T02:37:46Z"))
        mapOf(
            premium(expires = "\"2027-01-01T02:37:46Z\"") to active,
            // No end date: it never ends.
            premium(expires = "null") to active,
            premium(expires = "\"2026-12-25T03:00:00Z\"", grace = "\"2026-12-28T03:00:00Z\"") to active,
            premium(expires = "\"2026-12-25T03:00:00Z\"", grace = "\"2026-12-25T03:20:00Z\"") to EntitlementAnswer.Ended,
            PREMIUM_ENDED to EntitlementAnswer.Ended,
            // A customer who never had Premium.
            "" to EntitlementAnswer.Ended,
        ).forEach { (entitlements, expected) ->
            val engine = MockEngine { respond(customer(entitlements), HttpStatusCode.OK) }
            withClue(entitlements) {
                RevenueCatPromotionalGranter("k", engine).readEntitlement("u", "premium") shouldBe expected
            }
        }
    }

    "live client never reads a refused or unreadable answer as ended" {
        listOf(
            HttpStatusCode.Unauthorized to customer(PREMIUM_ENDED),
            HttpStatusCode.ServiceUnavailable to "",
            HttpStatusCode.OK to "<html>",
            HttpStatusCode.OK to "{}",
            HttpStatusCode.OK to """{"request_date_ms":1798169132000,"subscriber":{}}""",
            // Without the key `expires_date` nobody knows whether it ended.
            HttpStatusCode.OK to customer(""""premium":{"purchase_date":"2026-12-25T02:37:46Z"}"""),
            HttpStatusCode.OK to customer(premium(expires = "\"soon\"")),
        ).forEach { (status, body) ->
            val engine = MockEngine { respond(body, status) }
            withClue("$status $body") {
                RevenueCatPromotionalGranter("k", engine).readEntitlement("u", "premium")
                    .shouldBeInstanceOf<EntitlementAnswer.Failed>()
            }
        }
        val broken = MockEngine { throw RuntimeException("network down") }
        RevenueCatPromotionalGranter("k", broken).readEntitlement("u", "premium").shouldBeInstanceOf<EntitlementAnswer.Failed>()
    }

    "live client stops waiting for a slow answer" {
        val engine =
            MockEngine {
                delay(30.seconds)
                respond(customer(PREMIUM_ENDED), HttpStatusCode.OK)
            }
        RevenueCatPromotionalGranter("k", engine, readTimeout = 50.milliseconds).readEntitlement("u", "premium") shouldBe
            EntitlementAnswer.Failed("timeout")
    }
})

private fun premium(
    expires: String,
    grace: String = "null",
) = """"premium":{"expires_date":$expires,"grace_period_expires_date":$grace,""" +
    """"product_identifier":"rc_promo_premium_custom","purchase_date":"2026-12-25T02:37:46Z"}"""

/** The answer as staging gave it on 2026-12-25, asked at 03:25:32 UTC. */
private fun customer(entitlements: String) =
    """{"request_date":"2026-12-25T03:25:32Z","request_date_ms":1798169132000,""" +
        """"subscriber":{"entitlements":{$entitlements},"first_seen":"2026-10-03T04:14:00Z","subscriptions":{}}}"""

private val PREMIUM_ENDED = premium(expires = "\"2026-12-25T03:24:36Z\"")

private const val SUBSCRIBER_NOT_FOUND = """{"code":7259,"message":"The subscriber was not found."}"""
