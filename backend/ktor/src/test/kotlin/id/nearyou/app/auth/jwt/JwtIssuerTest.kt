package id.nearyou.app.auth.jwt

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.TokenExpiredException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Instant
import java.util.UUID

class JwtIssuerTest : StringSpec({
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-1")
    val issuer = JwtIssuer(keys)

    // Test-local oracle — JwtIssuer's production-dead verifier() helper was removed
    // (2026-06-10 audit, 01-#19); AuthPlugin owns the production verifier.
    val verifier = JWT.require(Algorithm.RSA256(keys.publicKey, keys.privateKey)).build()

    "round-trip: claims and kid header preserved" {
        val userId = UUID.randomUUID()
        val token = issuer.issueAccessToken(userId, tokenVersion = 7)

        val decoded = verifier.verify(token)
        decoded.subject shouldBe userId.toString()
        decoded.getClaim("token_version").asInt() shouldBe 7
        decoded.keyId shouldBe "test-1"
        (decoded.expiresAtAsInstant.epochSecond - decoded.issuedAtAsInstant.epochSecond) shouldBe 900L
    }

    "guest token: anonymous claims only, 24 h lifetime, a fresh jti each time" {
        val decoded = verifier.verify(issuer.issueGuestToken())

        decoded.claims.keys shouldBe setOf("scope", "jti", "iat", "exp")
        decoded.getClaim("scope").asString() shouldBe "guest"
        decoded.keyId shouldBe "test-1"
        (decoded.expiresAtAsInstant.epochSecond - decoded.issuedAtAsInstant.epochSecond) shouldBe 86_400L
        UUID.fromString(decoded.id) shouldNotBe UUID.fromString(verifier.verify(issuer.issueGuestToken()).id)
    }

    "expired token rejected" {
        val past = Instant.now().minusSeconds(3600)
        val expiredIssuer = JwtIssuer(keys, nowProvider = { past })
        val token = expiredIssuer.issueAccessToken(UUID.randomUUID(), tokenVersion = 1)

        shouldThrow<TokenExpiredException> {
            verifier.verify(token)
        }
    }
})
