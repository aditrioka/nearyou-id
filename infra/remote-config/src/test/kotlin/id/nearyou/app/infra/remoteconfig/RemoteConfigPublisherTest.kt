package id.nearyou.app.infra.remoteconfig

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream

/**
 * Tests for [FirebaseRemoteConfigServerPublisher]. The REST round-trip is
 * replaced with an in-memory [ServerTemplateTransport] fake (mirrors the read
 * side's [ConfigSource] substitution in [RemoteConfigClientTest]) so tests need
 * no real Firebase project. The production binding [HttpServerTemplateTransport] is
 * covered here for its access-token check and its gzip/ETag handling against a local
 * server that behaves as Google's does; its real round-trip is exercised at
 * staging deploy time via the smoke step.
 */
class RemoteConfigPublisherTest : StringSpec({

    val templateJson =
        """
        {
          "parameters": {
            "search_enabled": {"defaultValue": {"value": "false"}, "valueType": "BOOLEAN"},
            "moderation_match_threshold": {"defaultValue": {"value": "3"}, "valueType": "NUMBER"}
          },
          "version": {"versionNumber": "42"}
        }
        """.trimIndent()

    "fetchServerTemplate parses etag, version, and requested parameter values" {
        val publisher = publisherWith(TemplateHttpResponse(200, "etag-1", templateJson))
        val snapshot = publisher.fetchServerTemplate(setOf("search_enabled", "moderation_match_threshold", "absent_param"))
        snapshot!!.etag shouldBe "etag-1"
        snapshot.version shouldBe "42"
        snapshot.parameters["search_enabled"] shouldBe "false"
        snapshot.parameters["moderation_match_threshold"] shouldBe "3"
        snapshot.parameters["absent_param"].shouldBeNull()
    }

    "fetchServerTemplate returns null on a non-200 status" {
        val publisher = publisherWith(TemplateHttpResponse(500, "etag-1", "{}"))
        publisher.fetchServerTemplate(setOf("search_enabled")).shouldBeNull()
    }

    "fetchServerTemplate returns null when the ETag header is absent" {
        val publisher = publisherWith(TemplateHttpResponse(200, null, templateJson))
        publisher.fetchServerTemplate(setOf("search_enabled")).shouldBeNull()
    }

    "publishServerParameter publishes and returns the new ETag on a matching-version 200" {
        val transport =
            FakeTransport(TemplateHttpResponse(200, "etag-1", templateJson)) { _, _ ->
                TemplateHttpResponse(200, "etag-2", null)
            }
        val result =
            FirebaseRemoteConfigServerPublisher(transport)
                .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1")
        result.shouldBeInstanceOf<PublishResult.Published>()
        (result as PublishResult.Published).newEtag shouldBe "etag-2"
        transport.lastIfMatch shouldBe "etag-1"
        // The PUT body patched the target parameter and preserved the other one.
        val putBody = Json.parseToJsonElement(transport.lastPutBody!!) as JsonObject
        valueOf(putBody, "search_enabled") shouldBe "true"
        valueOf(putBody, "moderation_match_threshold") shouldBe "3"
    }

    "publishServerParameter rejects a stale render ETag without PUTting (no clobber)" {
        val transport = FakeTransport(TemplateHttpResponse(200, "etag-CURRENT", templateJson))
        val result =
            FirebaseRemoteConfigServerPublisher(transport)
                .publishServerParameter("search_enabled", "true", expectedEtag = "etag-STALE")
        result shouldBe PublishResult.StaleVersion
        transport.putCount shouldBe 0
    }

    "publishServerParameter maps a 412 on PUT to StaleVersion (get/put race)" {
        val transport =
            FakeTransport(TemplateHttpResponse(200, "etag-1", templateJson)) { _, _ ->
                TemplateHttpResponse(412, null, null)
            }
        FirebaseRemoteConfigServerPublisher(transport)
            .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe PublishResult.StaleVersion
    }

    "publishServerParameter maps a 403 on GET to WriteUnavailable" {
        val transport = FakeTransport(TemplateHttpResponse(403, null, null))
        FirebaseRemoteConfigServerPublisher(transport)
            .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe PublishResult.WriteUnavailable
    }

    "publishServerParameter maps a 403 on PUT to WriteUnavailable" {
        val transport =
            FakeTransport(TemplateHttpResponse(200, "etag-1", templateJson)) { _, _ ->
                TemplateHttpResponse(403, null, null)
            }
        FirebaseRemoteConfigServerPublisher(transport)
            .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe PublishResult.WriteUnavailable
    }

    "publishServerParameter maps an unexpected PUT status to Failed" {
        val transport =
            FakeTransport(TemplateHttpResponse(200, "etag-1", templateJson)) { _, _ ->
                TemplateHttpResponse(500, null, null)
            }
        val result =
            FirebaseRemoteConfigServerPublisher(transport)
                .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1")
        result.shouldBeInstanceOf<PublishResult.Failed>()
    }

    "patchParameterDefaultValue creates the parameter when absent and preserves others" {
        val patched =
            FirebaseRemoteConfigServerPublisher.patchParameterDefaultValue(templateJson, "attestation_mode", "warn")!!
        val root = Json.parseToJsonElement(patched) as JsonObject
        valueOf(root, "attestation_mode") shouldBe "warn"
        valueOf(root, "search_enabled") shouldBe "false"
        // version block preserved verbatim
        ((root["version"] as JsonObject)["versionNumber"] as JsonPrimitive).content shouldBe "42"
    }

    "a missing or empty access token fails the publish and sends no request" {
        val sentAuthorization = CopyOnWriteArrayList<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            sentAuthorization += exchange.requestHeaders.getFirst("Authorization")
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        server.start()
        try {
            fun publisherWithToken(token: AccessToken?) =
                FirebaseRemoteConfigServerPublisher(
                    HttpServerTemplateTransport(
                        credentials = FixedTokenCredentials(token),
                        projectId = "test-project",
                        baseUrl = "http://127.0.0.1:${server.address.port}",
                    ),
                )

            listOf(null, AccessToken("", null)).forEach { token ->
                val publisher = publisherWithToken(token)
                publisher.publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe
                    PublishResult.Failed("get:IllegalStateException")
                publisher.fetchServerTemplate(setOf("search_enabled")).shouldBeNull()
            }
            sentAuthorization shouldBe emptyList()

            // Control: with a token the same setup does reach the server.
            publisherWithToken(AccessToken("fake-token", null))
                .publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe PublishResult.WriteUnavailable
            sentAuthorization shouldBe listOf("Bearer fake-token")
        } finally {
            server.stop(0)
        }
    }

    "the HTTP transport asks for gzip, so Google sends the ETag, and unpacks the body" {
        val ifMatch = CopyOnWriteArrayList<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // As observed on the real endpoint: 200 either way, the ETag only on a gzip response.
        // The PUT answer is labelled gzip but is not: a corrupt body must not turn a done publish into a failure.
        server.createContext("/") { exchange ->
            if (exchange.requestMethod == "PUT") ifMatch += exchange.requestHeaders.getFirst("If-Match")
            val gzip = exchange.requestHeaders.getFirst("Accept-Encoding").orEmpty().contains("gzip")
            val plain = templateJson.toByteArray()
            val body =
                if (gzip && exchange.requestMethod == "GET") {
                    ByteArrayOutputStream().also {
                            out ->
                        GZIPOutputStream(out).use { it.write(plain) }
                    }.toByteArray()
                } else {
                    plain
                }
            if (gzip) {
                exchange.responseHeaders.add("Content-Encoding", "gzip")
                exchange.responseHeaders.add("ETag", if (exchange.requestMethod == "PUT") "etag-2" else "etag-1")
            }
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val publisher =
                FirebaseRemoteConfigServerPublisher(
                    HttpServerTemplateTransport(
                        credentials = FixedTokenCredentials(AccessToken("fake-token", null)),
                        projectId = "test-project",
                        baseUrl = "http://127.0.0.1:${server.address.port}",
                    ),
                )
            val snapshot = publisher.fetchServerTemplate(setOf("search_enabled"))
            snapshot?.etag shouldBe "etag-1"
            snapshot?.version shouldBe "42"
            snapshot?.parameters shouldBe mapOf("search_enabled" to "false")
            publisher.publishServerParameter("search_enabled", "true", expectedEtag = "etag-1") shouldBe PublishResult.Published("etag-2")
            ifMatch shouldBe listOf("etag-1")
        } finally {
            server.stop(0)
        }
    }

    "NoOpRemoteConfigPublisher is unconfigured, fetches nothing, and writes are unavailable" {
        NoOpRemoteConfigPublisher.isConfigured() shouldBe false
        NoOpRemoteConfigPublisher.fetchServerTemplate(setOf("search_enabled")).shouldBeNull()
        NoOpRemoteConfigPublisher.publishServerParameter("search_enabled", "true", "etag-1") shouldBe
            PublishResult.WriteUnavailable
    }
})

private fun valueOf(
    root: JsonObject,
    parameterName: String,
): String? {
    val parameters = root["parameters"] as? JsonObject ?: return null
    val parameter = parameters[parameterName] as? JsonObject ?: return null
    val default = parameter["defaultValue"] as? JsonObject ?: return null
    return (default["value"] as? JsonPrimitive)?.content
}

private fun publisherWith(getResponse: TemplateHttpResponse): FirebaseRemoteConfigServerPublisher =
    FirebaseRemoteConfigServerPublisher(FakeTransport(getResponse))

/** Credentials whose refresh leaves [token] as it is. */
private class FixedTokenCredentials(token: AccessToken?) : GoogleCredentials(newBuilder().setAccessToken(token)) {
    override fun refreshIfExpired() = Unit
}

private class FakeTransport(
    private val getResponse: TemplateHttpResponse,
    private val putResponder: (body: String, ifMatch: String) -> TemplateHttpResponse = { _, _ ->
        TemplateHttpResponse(200, "etag-new", null)
    },
) : ServerTemplateTransport {
    var putCount = 0
    var lastPutBody: String? = null
    var lastIfMatch: String? = null

    override fun get(): TemplateHttpResponse = getResponse

    override fun put(
        templateJson: String,
        ifMatchEtag: String,
    ): TemplateHttpResponse {
        putCount++
        lastPutBody = templateJson
        lastIfMatch = ifMatchEtag
        return putResponder(templateJson, ifMatchEtag)
    }
}
