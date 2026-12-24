package id.nearyou.app.referral

import com.sun.net.httpserver.HttpServer
import id.nearyou.app.infra.revenuecatapi.GrantRequest
import id.nearyou.app.infra.revenuecatapi.GrantResult
import id.nearyou.app.infra.revenuecatapi.RevenueCatPromotionalGranter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

/**
 * The grant client over a real socket, on the libraries the server ships. It lives here and not in
 * `:infra:revenuecat-api`, because only the backend resolves the newer Apache HttpClient (through
 * firebase-admin) that unpacks a gzip answer by itself. Ktor then compares the unpacked size with
 * the `Content-Length` of the packed one and throws, although RevenueCat has accepted the grant.
 */
class RevenueCatCompressedAnswerTest : StringSpec({

    "a grant counts as dispatched when RevenueCat compresses its answers" {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.readAllBytes()
            var body = """{"subscriber":{"entitlements":{"premium":{}}},"padding":"${"x".repeat(1000)}"}""".toByteArray()
            if ("gzip" in exchange.requestHeaders.getFirst("Accept-Encoding").orEmpty()) {
                body = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(body) } }.toByteArray()
                exchange.responseHeaders.add("Content-Encoding", "gzip")
            }
            exchange.sendResponseHeaders(201, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            RevenueCatPromotionalGranter("sk_test", baseUrl = "http://127.0.0.1:${server.address.port}")
                .grant(GrantRequest("user-123", "premium", 999L, "d")) shouldBe GrantResult.Dispatched
        } finally {
            server.stop(0)
        }
    }
})
