package id.nearyou.app.auth.provider

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import java.util.Base64

class MalformedIdTokenTest : StringSpec({

    "a malformed id_token is refused with a fixed text, never the parser's own message" {
        val base64 = Base64.getUrlEncoder().withoutPadding()
        val notJson = List(3) { base64.encodeToString("sentinel".toByteArray()) }.joinToString(".")
        val cache = JwksCache(HttpClient(MockEngine { error("keys must not be fetched") }), "https://example.test/jwks")

        listOf(GoogleIdTokenVerifier(cache, setOf("aud")), AppleIdTokenVerifier(cache, setOf("aud"))).forEach { verifier ->
            shouldThrow<InvalidIdTokenException> { verifier.verify(notJson) }.message shouldBe "malformed id_token"
        }
    }
})
