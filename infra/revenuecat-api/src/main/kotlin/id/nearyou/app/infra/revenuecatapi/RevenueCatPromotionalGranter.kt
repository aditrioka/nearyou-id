package id.nearyou.app.infra.revenuecatapi

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.apache5.Apache5
import io.ktor.client.plugins.defaultRequest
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
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Live RevenueCat v1 client (raw Ktor, no vendor SDK): grants a promotional entitlement and reads its state.
 *
 * Endpoint (verified 2026-06-20, tasks 1.1):
 * `POST https://api.revenuecat.com/v1/subscribers/{app_user_id}/entitlements/{entitlement_id}/promotional`
 * authenticated by the project **secret** API key as a Bearer token; the body carries
 * the absolute `end_time_ms`. A 2xx response means the entitlement was granted/extended.
 *
 * RevenueCat knows a user only once the app's SDK has registered them, and answers a grant to
 * anyone else with 404 (code 7259). On a 404 the client therefore reads
 * `GET /v1/subscribers/{app_user_id}`, which creates the missing customer, and repeats the
 * grant once.
 *
 * The [HttpClient] engine is injectable so tests bind a `MockEngine`; production uses
 * [Apache5]. The instance is constructed once (via [referralEntitlementGranter]) and
 * lives for the app's lifetime.
 */
class RevenueCatPromotionalGranter(
    private val secretApiKey: String,
    engine: HttpClientEngine = Apache5.create(),
    private val baseUrl: String = REVENUECAT_API_BASE,
    /** RevenueCat gives a webhook 60 seconds, and the answer decides one. */
    private val readTimeout: Duration = 10.seconds,
) : ReferralEntitlementGranter {
    private val log = LoggerFactory.getLogger(RevenueCatPromotionalGranter::class.java)
    private val client =
        HttpClient(engine) {
            defaultRequest {
                header(HttpHeaders.Authorization, "Bearer $secretApiKey")
                // The backend resolves an Apache HttpClient that unpacks gzip by itself but keeps the packed
                // Content-Length. Ktor then throws on the mismatch, after RevenueCat accepted the grant.
                header(HttpHeaders.AcceptEncoding, "identity")
            }
        }
    private val json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

    override fun isConfigured(): Boolean = true

    override suspend fun grant(request: GrantRequest): GrantResult {
        val customerUrl = customerUrl(request.appUserId)
        return try {
            var response = postGrant(customerUrl, request)
            if (response.status == HttpStatusCode.NotFound && createCustomer(customerUrl, request.dedupKey)) {
                response = postGrant(customerUrl, request)
            }
            if (response.status.isSuccess()) {
                GrantResult.Dispatched
            } else {
                // Body may carry RevenueCat's error detail; do NOT log the secret.
                val detail = runCatching { response.bodyAsText() }.getOrDefault("")
                log.warn(
                    "event=revenuecat_grant_rejected status={} dedup_key={} detail={}",
                    response.status.value,
                    request.dedupKey,
                    detail.take(ERROR_DETAIL_MAX),
                )
                GrantResult.Failed("status=${response.status.value}")
            }
        } catch (t: Throwable) {
            log.warn(
                "event=revenuecat_grant_error dedup_key={} error={}",
                request.dedupKey,
                t.message,
            )
            GrantResult.Failed(t.message ?: t::class.simpleName ?: "unknown")
        }
    }

    override suspend fun readEntitlement(
        appUserId: String,
        entitlementId: String,
    ): EntitlementAnswer =
        try {
            withTimeoutOrNull(readTimeout) {
                val response = client.get(customerUrl(appUserId))
                if (response.status.isSuccess()) {
                    json.decodeFromString<CustomerAnswer>(response.bodyAsText()).entitlement(entitlementId)
                } else {
                    EntitlementAnswer.Failed("status=${response.status.value}")
                }
            } ?: EntitlementAnswer.Failed("timeout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The class only: the message of a parse error can quote the customer's data.
            EntitlementAnswer.Failed(e::class.simpleName ?: "unknown")
        }

    private fun customerUrl(appUserId: String) = "$baseUrl/v1/subscribers/${appUserId.encodePathSegment()}"

    private suspend fun postGrant(
        customerUrl: String,
        request: GrantRequest,
    ): HttpResponse =
        client.post("$customerUrl/entitlements/${request.entitlementId.encodePathSegment()}/promotional") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(PromotionalGrantBody(endTimeMs = request.endTimeMs)))
        }

    /** RevenueCat's "Get or Create Customer": 200 when it exists, 201 when this call created it. */
    private suspend fun createCustomer(
        customerUrl: String,
        dedupKey: String,
    ): Boolean {
        val status = client.get(customerUrl).status
        if (!status.isSuccess()) {
            log.warn("event=revenuecat_customer_create_failed status={} dedup_key={}", status.value, dedupKey)
        }
        return status.isSuccess()
    }

    @Serializable
    private data class PromotionalGrantBody(
        @SerialName("end_time_ms") val endTimeMs: Long,
    )

    /** Fields without a default are required: an answer that lacks one is unreadable, never "ended". */
    @Serializable
    private data class CustomerAnswer(
        @SerialName("request_date_ms") val requestDateMs: Long,
        val subscriber: Subscriber,
    ) {
        fun entitlement(id: String): EntitlementAnswer {
            val entitlement = subscriber.entitlements[id] ?: return EntitlementAnswer.Ended
            val askedAt = Instant.ofEpochMilli(requestDateMs)
            val active =
                entitlement.expiresDate == null ||
                    listOfNotNull(entitlement.expiresDate, entitlement.gracePeriodExpiresDate).any { Instant.parse(it) > askedAt }
            return if (active) EntitlementAnswer.Active(Instant.parse(entitlement.purchaseDate)) else EntitlementAnswer.Ended
        }
    }

    @Serializable
    private data class Subscriber(val entitlements: Map<String, Entitlement>)

    @Serializable
    private data class Entitlement(
        /** `null` for an entitlement that never ends. */
        @SerialName("expires_date") val expiresDate: String?,
        @SerialName("grace_period_expires_date") val gracePeriodExpiresDate: String? = null,
        @SerialName("purchase_date") val purchaseDate: String,
    )

    private companion object {
        const val REVENUECAT_API_BASE = "https://api.revenuecat.com"
        const val ERROR_DETAIL_MAX = 500
    }
}

/** Percent-encodes a single path segment (app-user id / entitlement id) for the URL. */
private fun String.encodePathSegment(): String = encodeURLPathPart()
