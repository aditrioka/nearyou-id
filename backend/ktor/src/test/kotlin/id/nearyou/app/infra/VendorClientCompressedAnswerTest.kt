package id.nearyou.app.infra

import com.sun.net.httpserver.HttpServer
import id.nearyou.app.infra.cloudflareimages.CloudflareImageStore
import id.nearyou.app.infra.cloudflareimages.CloudflareImagesConfig
import id.nearyou.app.infra.openaimoderation.OpenAiModerationClient
import id.nearyou.app.infra.resend.EmailTemplate
import id.nearyou.app.infra.resend.ResendConfig
import id.nearyou.app.infra.resend.ResendEmailSender
import id.nearyou.app.infra.resend.SendResult
import id.nearyou.app.infra.revenuecatapi.EntitlementAnswer
import id.nearyou.app.infra.revenuecatapi.GrantRequest
import id.nearyou.app.infra.revenuecatapi.GrantResult
import id.nearyou.app.infra.revenuecatapi.RevenueCatPromotionalGranter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.apache5.Apache5
import org.apache.hc.client5.http.HttpRoute
import org.apache.hc.core5.http.HttpHost
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

/**
 * Every vendor client on Ktor's Apache5 engine, over a real socket and on the libraries the server
 * ships. It lives here and not in the `:infra:*` modules, because only the backend resolves the newer
 * Apache HttpClient (through firebase-admin) that unpacks a gzip answer by itself. Ktor then compares
 * the unpacked size with the `Content-Length` of the packed one and throws, although the vendor has
 * done the work.
 */
class VendorClientCompressedAnswerTest : StringSpec({

    val answer =
        """{"id":"msg-1","results":[{"category_scores":{"hate":0.5}}],"success":true,"result":{"id":"img-1"},""" +
            """"request_date_ms":1,"subscriber":{"entitlements":{}},"x":"${"x".repeat(1000)}"}"""
    val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.requestBody.readAllBytes()
                var body = answer.toByteArray()
                if ("gzip" in exchange.requestHeaders.getFirst("Accept-Encoding").orEmpty()) {
                    body = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(body) } }.toByteArray()
                    exchange.responseHeaders.add("Content-Encoding", "gzip")
                }
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }

    // The real engine; only the connection goes to the local server instead of the vendor's host.
    val engine =
        Apache5.create {
            customizeClient {
                setRoutePlanner { _, _ -> HttpRoute(HttpHost("http", "127.0.0.1", server.address.port)) }
            }
        }

    afterSpec {
        engine.close()
        server.stop(0)
    }

    "RevenueCat: the grant counts as dispatched" {
        RevenueCatPromotionalGranter("test-key", engine)
            .grant(GrantRequest("user-123", "premium", 999L, "d")) shouldBe GrantResult.Dispatched
    }

    "RevenueCat: the customer is read" {
        RevenueCatPromotionalGranter("test-key", engine).readEntitlement("user-123", "premium") shouldBe EntitlementAnswer.Ended
    }

    "OpenAI: the moderation score is read" {
        OpenAiModerationClient("test-key", engine = engine).analyze("halo").categoryScores shouldBe mapOf("hate" to 0.5)
    }

    "Resend: the email counts as sent" {
        ResendEmailSender(ResendConfig(apiKey = "test-key", fromAddress = "a@example.test"), engine)
            .send("b@example.test", EmailTemplate("s", "<p>h</p>", "t"), "k") shouldBe SendResult.Sent("msg-1")
    }

    "Cloudflare Images: the stored image is read and deleted" {
        val store = CloudflareImageStore(CloudflareImagesConfig("test-token", "acc", "hash", "https://img.example.test"), engine)
        store.upload(byteArrayOf(1), "image/jpeg", "a.jpg").imageId shouldBe "img-1"
        store.delete("img-1")
    }
})
