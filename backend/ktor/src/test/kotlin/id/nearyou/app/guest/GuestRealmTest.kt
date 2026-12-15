package id.nearyou.app.guest

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTCreator
import com.auth0.jwt.algorithms.Algorithm
import id.nearyou.app.auth.AUTH_PROVIDER_APPEAL
import id.nearyou.app.auth.installAuth
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.auth.session.InMemoryUsers
import id.nearyou.app.auth.session.userRow
import id.nearyou.app.common.AppJson
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.image.ImageDeliveryUrls
import id.nearyou.app.infra.repo.PostsGlobalRepository
import id.nearyou.app.infra.repo.PostsGuestRepository
import id.nearyou.app.infra.repo.TimelineRow
import id.nearyou.app.infra.repo.UserRepository
import id.nearyou.app.infra.repo.UserRow
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.TimelineReadRateLimiter
import id.nearyou.app.timeline.globalTimelineRoutes
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.util.Date
import java.util.UUID

private const val GUEST_FEED = "/api/v1/guest/timeline/global"
private const val SIGNED_IN_FEED = "/api/v1/timeline/global"
private const val APPEAL_ROUTE = "/appeal-realm"

/**
 * Realm separation (`auth-jwt` § "Guest tokens are confined to the guest realm") over the real
 * [installAuth], the real guest feed and the real signed-in Global feed.
 */
class GuestRealmTest : StringSpec({
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-guest")
    val issuer = JwtIssuer(keys)
    val user = userRow()
    var userReads = 0
    var signedInReads = 0
    var guestReads = 0
    val users =
        object : UserRepository by InMemoryUsers(listOf(user)) {
            override fun findById(id: UUID): UserRow? = user.takeIf { it.id == id }.also { userReads++ }
        }
    val signedInPosts =
        object : PostsGlobalRepository {
            override fun global(
                viewerId: UUID,
                cursorCreatedAt: Instant?,
                cursorPostId: UUID?,
                limit: Int,
            ): List<TimelineRow> = emptyList<TimelineRow>().also { signedInReads++ }
        }

    beforeTest {
        userReads = 0
        signedInReads = 0
        guestReads = 0
    }

    fun guestToken(
        signingKeys: RsaKeyLoader = keys,
        claims: JWTCreator.Builder.() -> JWTCreator.Builder,
    ): String =
        JWT.create()
            .withExpiresAt(Date.from(Instant.now().plusSeconds(60)))
            .claims()
            .sign(Algorithm.RSA256(signingKeys.publicKey, signingKeys.privateKey))

    suspend fun withRealms(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                install(ContentNegotiation) { json(AppJson) }
                installAuth(keys, users)
                val limiter = TimelineReadRateLimiter(InMemoryRateLimiter())
                guestTimelineRoutes(GuestTimelineService(PostsGuestRepository { listOf(guestRow()).also { guestReads++ } }), limiter)
                globalTimelineRoutes(GlobalTimelineService(signedInPosts), limiter, ImageDeliveryUrls { null })
                routing { authenticate(AUTH_PROVIDER_APPEAL) { get(APPEAL_ROUTE) { call.respondText("ok") } } }
            }
            block()
        }

    suspend fun ApplicationTestBuilder.read(
        path: String,
        authorization: String?,
    ): HttpResponse = client.get(path) { authorization?.let { header(HttpHeaders.Authorization, it) } }

    suspend fun HttpResponse.shouldBeRejected(clue: String) =
        withClue(clue) {
            status shouldBe HttpStatusCode.Unauthorized
            bodyAsText() shouldContain "\"code\":\"token_revoked\""
        }

    "a valid guest token opens the guest feed without reading a user" {
        withRealms {
            read(GUEST_FEED, "Guest ${issuer.issueGuestToken()}").status shouldBe HttpStatusCode.OK
            userReads shouldBe 0
            guestReads shouldBe 1
        }
    }

    "the guest feed rejects no token, the wrong scheme, and user and appeal tokens in both schemes" {
        withRealms {
            read(GUEST_FEED, null).shouldBeRejected("no token")
            read(GUEST_FEED, "Bearer ${issuer.issueGuestToken()}").shouldBeRejected("guest token as Bearer")
            for (scheme in listOf("Guest", "Bearer")) {
                read(GUEST_FEED, "$scheme ${issuer.issueAccessToken(user.id, 0)}").shouldBeRejected("user token as $scheme")
                read(GUEST_FEED, "$scheme ${issuer.issueAppealToken(user.id, 0)}").shouldBeRejected("appeal token as $scheme")
            }
            guestReads shouldBe 0
        }
    }

    "the signed-in feed and the appeal realm reject a guest token in both schemes" {
        withRealms {
            // Control: both routes do answer a user token.
            read(SIGNED_IN_FEED, "Bearer ${issuer.issueAccessToken(user.id, 0)}").status shouldBe HttpStatusCode.OK
            read(APPEAL_ROUTE, "Bearer ${issuer.issueAppealToken(user.id, 0)}").status shouldBe HttpStatusCode.OK
            userReads = 0
            signedInReads = 0

            read(SIGNED_IN_FEED, null).shouldBeRejected("signed-in feed without a token")
            for (path in listOf(SIGNED_IN_FEED, APPEAL_ROUTE)) {
                for (scheme in listOf("Guest", "Bearer")) {
                    read(path, "$scheme ${issuer.issueGuestToken()}").shouldBeRejected("$path as $scheme")
                }
            }
            userReads shouldBe 0
            signedInReads shouldBe 0
        }
    }

    "the guest feed rejects expired, forged and malformed guest tokens" {
        val jti = UUID.randomUUID().toString()
        val otherKeys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "other")
        withRealms {
            // Control: the helper builds a token the realm accepts when every claim is right.
            read(GUEST_FEED, "Guest ${guestToken { withJWTId(jti).withClaim("scope", "guest") }}").status shouldBe HttpStatusCode.OK

            val expired = JwtIssuer(keys, nowProvider = { Instant.now().minusSeconds(86_401) }).issueGuestToken()
            read(GUEST_FEED, "Guest $expired").shouldBeRejected("expired")
            read(GUEST_FEED, "Guest ${JwtIssuer(otherKeys).issueGuestToken()}").shouldBeRejected("other key")
            read(GUEST_FEED, "Guest ${guestToken { withClaim("scope", "guest") }}").shouldBeRejected("no jti")
            read(GUEST_FEED, "Guest ${guestToken { withJWTId("not-a-uuid").withClaim("scope", "guest") }}")
                .shouldBeRejected("jti is not a UUID")
            read(GUEST_FEED, "Guest ${guestToken { withJWTId(jti) }}").shouldBeRejected("no scope")
            read(GUEST_FEED, "Guest ${guestToken { withJWTId(jti).withClaim("scope", "appeal") }}").shouldBeRejected("wrong scope")
        }
    }
})
