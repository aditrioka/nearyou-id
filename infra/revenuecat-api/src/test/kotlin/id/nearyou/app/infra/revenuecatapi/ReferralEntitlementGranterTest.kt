package id.nearyou.app.infra.revenuecatapi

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
})

private const val SUBSCRIBER_NOT_FOUND = """{"code":7259,"message":"The subscriber was not found."}"""
