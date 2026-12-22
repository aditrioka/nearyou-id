package id.nearyou.app.auth.routes

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.auth0.jwt.JWT
import id.nearyou.app.auth.AuthRateLimiter
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.auth.loginhistory.InMemoryLoginEvents
import id.nearyou.app.auth.loginhistory.LoginEventRecorder
import id.nearyou.app.auth.loginhistory.LoginEventType
import id.nearyou.app.auth.provider.InvalidIdTokenException
import id.nearyou.app.auth.provider.ProviderIdTokenVerifier
import id.nearyou.app.auth.provider.VerifiedIdToken
import id.nearyou.app.auth.session.InMemoryLogoutService
import id.nearyou.app.auth.session.InMemoryRefreshTokens
import id.nearyou.app.auth.session.InMemoryUsers
import id.nearyou.app.auth.session.RefreshTokenService
import id.nearyou.app.auth.session.userRow
import id.nearyou.app.common.AppJson
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.repo.RefreshTokenRow
import id.nearyou.app.infra.repo.UserRow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Instant
import ch.qos.logback.classic.Logger as LogbackLogger
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientCN

private fun sha256Hex(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
    return digest.joinToString("") { "%02x".format(it) }
}

private class StaticVerifier(
    private val sub: String,
    private val email: String? = null,
) : ProviderIdTokenVerifier {
    override suspend fun verify(idToken: String): VerifiedIdToken {
        if (idToken == "bad") throw InvalidIdTokenException("forced failure")
        return VerifiedIdToken(sub = sub, email = email)
    }
}

class SignInFlowTest : StringSpec({
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-signin")
    val jwtIssuer = JwtIssuer(keys)
    val now = Instant.parse("2026-04-20T10:00:00Z")

    suspend fun setup(
        users: InMemoryUsers,
        verifier: ProviderIdTokenVerifier,
        loginEvents: InMemoryLoginEvents = InMemoryLoginEvents(),
        block: suspend io.ktor.server.testing.ApplicationTestBuilder.(refreshTokens: InMemoryRefreshTokens) -> Unit,
    ) {
        val tokens = InMemoryRefreshTokens()
        val service = RefreshTokenService(tokens, users, nowProvider = { now })
        testApplication {
            application {
                // Use the SHARED production AppJson (explicitNulls = false) so wire-shape assertions
                // (notably the permanent-ban suspended_until OMISSION) reflect what production emits —
                // the Ktor-default json() has explicitNulls = true and would serialize an explicit
                // null this server never sends (appeal-sign-in-ban-distinction review finding).
                install(ContentNegotiation) { json(AppJson) }
                install(Authentication) {
                    configureUserJwt(keys, users, nowProvider = { now })
                }
                authRoutes(
                    Providers(google = verifier, apple = verifier),
                    users,
                    service,
                    jwtIssuer,
                    LoginEventRecorder(loginEvents),
                    AuthRateLimiter(NoOpRateLimiter()),
                    InMemoryLogoutService(service, tokens, users),
                )
            }
            block(tokens)
        }
    }

    "existing user signs in successfully" {
        val sub = "google-sub-1"
        val user = userRow(googleIdHash = sha256Hex(sub), tokenVersion = 0)
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { tokens ->
            val client =
                createClient {
                    install(ClientCN) { json() }
                }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.OK
            val body: TokenPairResponse = response.body()
            body.expiresIn shouldBe 900L
            body.accessToken shouldNotBe ""
            body.refreshToken shouldNotBe ""
            tokens.rows.size shouldBe 1
        }
    }

    "unknown user → 404 user_not_found" {
        setup(InMemoryUsers(), StaticVerifier("google-unknown")) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.NotFound
            response.bodyAsText() shouldContain "user_not_found"
        }
    }

    // #632 auth-signin § "Soft-deleted account is treated as no account at sign-in": checked BEFORE the ban
    // branch, so a soft-deleted banned account never receives a scope=appeal token.
    "soft-deleted banned user → 404 user_not_found, NO appeal_token, NO refresh row, NO login event" {
        val sub = "google-deleted-banned"
        val user =
            userRow(googleIdHash = sha256Hex(sub), isBanned = true, deletedAt = now.minusSeconds(24 * 3600))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.NotFound
            val body = response.bodyAsText()
            body shouldContain "user_not_found"
            (body.contains("appeal_token")) shouldBe false
            tokens.rows.size shouldBe 0
            events.recorded.shouldBeEmpty()
        }
    }

    "soft-deleted non-banned user → 404 user_not_found, NO token pair, NO refresh row, NO login event" {
        val sub = "google-deleted"
        val user = userRow(googleIdHash = sha256Hex(sub), deletedAt = now.minusSeconds(24 * 3600))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.NotFound
            val body = response.bodyAsText()
            body shouldContain "user_not_found"
            (body.contains("access_token")) shouldBe false
            (body.contains("refresh_token")) shouldBe false
            tokens.rows.size shouldBe 0
            events.recorded.shouldBeEmpty()
        }
    }

    "permanently-banned user → 403 account_banned, suspended_until null, limited appeal_token, NO refresh row" {
        val sub = "google-banned"
        // A non-default token_version (7) so the claim assertion proves the route copies the
        // user's CURRENT version, not a hardcoded constant. suspended_until defaults null (permanent).
        val user = userRow(googleIdHash = sha256Hex(sub), isBanned = true, tokenVersion = 7)
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.Forbidden
            val body = response.bodyAsText()
            body shouldContain "account_banned"
            // content-moderation-appeal: the 403 carries the limited appeal token so the
            // actioned user can reach the ban-exempt appeal realm …
            body shouldContain "appeal_token"
            // … with the spec'd limited-credential claims: scope=appeal, the user's current
            // token_version (7), and a TTL of at most one hour.
            val appealToken = Json.parseToJsonElement(body).jsonObject["appeal_token"]!!.jsonPrimitive.content
            val decoded = JWT.decode(appealToken)
            decoded.getClaim("scope").asString() shouldBe "appeal"
            decoded.getClaim("token_version").asInt() shouldBe 7
            ((decoded.expiresAt.time - decoded.issuedAt.time) / 1000L) shouldBe 3600L
            // appeal-sign-in-ban-distinction: a permanent ban has NO suspended_until on the wire —
            // the shared AppJson (explicitNulls = false) omits the null-valued field. Absent (or an
            // explicit null) both read as "no suspension expiry" → the client routes to permanent.
            val suspendedUntilField = Json.parseToJsonElement(body).jsonObject["suspended_until"]
            (suspendedUntilField == null || suspendedUntilField is JsonNull) shouldBe true
            // … and NO normal access/refresh token is issued (no refresh_tokens row).
            tokens.rows.size shouldBe 0
        }
    }

    "suspended user → 403 account_banned, suspended_until the future expiry, with a limited appeal_token and NO refresh row" {
        val sub = "google-suspended"
        // A 7-day suspension is is_banned = TRUE with a future suspended_until.
        val suspendedUntil = now.plusSeconds(7 * 24 * 3600)
        val user =
            userRow(googleIdHash = sha256Hex(sub), isBanned = true, suspendedUntil = suspendedUntil, tokenVersion = 3)
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            response.status shouldBe HttpStatusCode.Forbidden
            val body = response.bodyAsText()
            // The code stays account_banned for a suspension (the distinction is the field).
            body shouldContain "account_banned"
            // appeal-sign-in-ban-distinction: suspended_until echoes the ISO-8601 expiry so the
            // client routes to the in-app appeal form.
            Json.parseToJsonElement(body).jsonObject["suspended_until"]!!.jsonPrimitive.content shouldBe
                suspendedUntil.toString()
            // The same limited appeal-token contract applies to a suspension (scope=appeal,
            // the user's current token_version (3), ≤1h).
            val appealToken = Json.parseToJsonElement(body).jsonObject["appeal_token"]!!.jsonPrimitive.content
            val decoded = JWT.decode(appealToken)
            decoded.getClaim("scope").asString() shouldBe "appeal"
            decoded.getClaim("token_version").asInt() shouldBe 3
            ((decoded.expiresAt.time - decoded.issuedAt.time) / 1000L) shouldBe 3600L
            // No normal access/refresh token is issued for a suspension either.
            tokens.rows.size shouldBe 0
        }
    }

    "invalid id_token → 401 invalid_id_token" {
        setup(InMemoryUsers(), StaticVerifier("anything")) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "bad"))
                }
            response.status shouldBe HttpStatusCode.Unauthorized
            response.bodyAsText() shouldContain "invalid_id_token"
        }
    }

    "device_fingerprint_hash persisted on refresh row" {
        val sub = "google-fp"
        val user = userRow(googleIdHash = sha256Hex(sub))
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            client.post("/api/v1/auth/signin") {
                contentType(ContentType.Application.Json)
                setBody(SignInRequest(provider = "google", idToken = "ok", deviceFingerprintHash = "fp-abc"))
            }
            tokens.rows.values.single().deviceFingerprintHash shouldBe "fp-abc"
        }
    }

    "refresh endpoint rotates and issues new tokens" {
        val sub = "google-refresh"
        val user = userRow(googleIdHash = sha256Hex(sub))
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()

            val refreshed: TokenPairResponse =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }.body()

            // refresh tokens are random bytes — must differ
            refreshed.refreshToken shouldNotBe signin.refreshToken
            // access tokens may be identical under a fixed-time test clock
            refreshed.expiresIn shouldBe 900L
        }
    }

    "refresh allows an active account → 200 with a new token pair (D8 regression: healthy path unaffected)" {
        val sub = "google-refresh-active-guard"
        val user = userRow(googleIdHash = sha256Hex(sub))
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()

            val response =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            response.status shouldBe HttpStatusCode.OK
            val refreshed: TokenPairResponse = response.body()
            refreshed.refreshToken shouldNotBe signin.refreshToken
            refreshed.expiresIn shouldBe 900L
        }
    }

    "refresh denies a permanently-banned account → 403 account_banned, no new access token" {
        val sub = "google-refresh-banned"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val users = InMemoryUsers(listOf(user))
        setup(users, StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()
            // The account is permanently banned AFTER a valid session exists.
            users.rows[user.id] = users.rows[user.id]!!.copy(isBanned = true, suspendedUntil = null)

            val response =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            response.status shouldBe HttpStatusCode.Forbidden
            response.bodyAsText() shouldContain "account_banned"
        }
    }

    "refresh denies an actively-suspended account → 403 account_banned" {
        val sub = "google-refresh-suspended"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val users = InMemoryUsers(listOf(user))
        setup(users, StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()
            // A 7-day suspension is is_banned = TRUE with a future suspended_until.
            users.rows[user.id] = users.rows[user.id]!!.copy(isBanned = true, suspendedUntil = now.plusSeconds(7 * 24 * 3600))

            val response =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            response.status shouldBe HttpStatusCode.Forbidden
            response.bodyAsText() shouldContain "account_banned"
        }
    }

    "refresh denies a soft-deleted account → 401 token_revoked" {
        val sub = "google-refresh-deleted"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val users = InMemoryUsers(listOf(user))
        setup(users, StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()
            users.rows[user.id] = users.rows[user.id]!!.copy(deletedAt = now)

            val response =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            response.status shouldBe HttpStatusCode.Unauthorized
            response.bodyAsText() shouldContain "token_revoked"
        }
    }

    // auth-session § "A refused refresh is recognisable as the server's own answer" (#677): the mobile app ends the
    // session on a 401/403 with this body and keeps it on any other failure, so the wire is pinned per refusal.
    data class Refusal(
        val name: String,
        val status: HttpStatusCode,
        val code: String,
        val arrange: (InMemoryUsers, InMemoryRefreshTokens) -> Unit,
    )

    fun InMemoryUsers.change(edit: (UserRow) -> UserRow) = rows.replaceAll { _, row -> edit(row) }

    fun InMemoryRefreshTokens.change(edit: (RefreshTokenRow) -> RefreshTokenRow) = rows.replaceAll { _, row -> edit(row) }

    listOf(
        Refusal("unknown token", HttpStatusCode.Unauthorized, "refresh_token_invalid") { _, tokens -> tokens.rows.clear() },
        Refusal("revoked token", HttpStatusCode.Unauthorized, "refresh_token_invalid") { _, tokens ->
            tokens.change { it.copy(revokedAt = now) }
        },
        Refusal("expired token", HttpStatusCode.Unauthorized, "refresh_token_invalid") { _, tokens ->
            tokens.change { it.copy(expiresAt = now.minusSeconds(1)) }
        },
        Refusal("replay after the overlap", HttpStatusCode.Unauthorized, "token_reuse_detected") { _, tokens ->
            tokens.change { it.copy(usedAt = now.minusSeconds(60)) }
        },
        Refusal("soft-deleted owner", HttpStatusCode.Unauthorized, "token_revoked") { users, _ ->
            users.change { it.copy(deletedAt = now) }
        },
        Refusal("owner gone", HttpStatusCode.Unauthorized, "token_revoked") { users, _ -> users.rows.clear() },
        Refusal("banned owner", HttpStatusCode.Forbidden, "account_banned") { users, _ -> users.change { it.copy(isBanned = true) } },
        Refusal("suspended owner", HttpStatusCode.Forbidden, "account_banned") { users, _ ->
            users.change { it.copy(isBanned = true, suspendedUntil = now.plusSeconds(7 * 24 * 3600)) }
        },
    ).forEach { refusal ->
        "refused refresh, ${refusal.name} → ${refusal.status.value} ${refusal.code} in the JSON error body" {
            val sub = "google-refusal"
            val users = InMemoryUsers(listOf(userRow(googleIdHash = sha256Hex(sub))))
            setup(users, StaticVerifier(sub)) { tokens ->
                val client = createClient { install(ClientCN) { json() } }
                val signin: TokenPairResponse =
                    client.post("/api/v1/auth/signin") {
                        contentType(ContentType.Application.Json)
                        setBody(SignInRequest(provider = "google", idToken = "ok"))
                    }.body()
                refusal.arrange(users, tokens)

                val response =
                    client.post("/api/v1/auth/refresh") {
                        contentType(ContentType.Application.Json)
                        setBody(RefreshRequest(refreshToken = signin.refreshToken))
                    }

                response.status shouldBe refusal.status
                response.contentType()?.withoutParameters() shouldBe ContentType.Application.Json
                val code = Json.parseToJsonElement(response.bodyAsText()).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive
                code.isString shouldBe true
                code.content shouldBe refusal.code
            }
        }
    }

    "unreadable refresh body → 400 invalid_request, not a refusal" {
        setup(InMemoryUsers(), StaticVerifier("google-unreadable")) { _ ->
            listOf("{}", "not json").forEach { body ->
                val response =
                    client.post("/api/v1/auth/refresh") {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }
                response.status shouldBe HttpStatusCode.BadRequest
                response.bodyAsText() shouldContain "invalid_request"
            }
        }
    }

    // Installed apps send exactly this body. A new required field would leave them with a dead session.
    "refresh accepts a body that holds only refresh_token" {
        val sub = "google-refresh-minimal"
        setup(InMemoryUsers(listOf(userRow(googleIdHash = sha256Hex(sub)))), StaticVerifier(sub)) { _ ->
            val jsonClient = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                jsonClient.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()

            val response =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"refresh_token":"${signin.refreshToken}"}""")
                }

            response.status shouldBe HttpStatusCode.OK
        }
    }

    "logout-all bumps token_version" {
        val sub = "google-logout"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val users = InMemoryUsers(listOf(user))
        setup(users, StaticVerifier(sub)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()

            val response =
                client.post("/api/v1/auth/logout-all") {
                    bearerAuth(signin.accessToken)
                }
            response.status shouldBe HttpStatusCode.NoContent
            users.rows[user.id]!!.tokenVersion shouldBe 1
        }
    }

    "a successful sign-in records a signin login event (clientIp + hashed identifier)" {
        val sub = "google-le-signin"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            client.post("/api/v1/auth/signin") {
                header("CF-Connecting-IP", "203.0.113.9")
                contentType(ContentType.Application.Json)
                setBody(SignInRequest(provider = "google", idToken = "ok", deviceFingerprintHash = "fp-le"))
            }
            events.recorded shouldHaveSize 1
            val e = events.recorded.single()
            e.eventType shouldBe LoginEventType.SIGNIN
            e.userId shouldBe user.id
            // The IP comes from the clientIp ladder (CF-Connecting-IP here), not a raw header read.
            e.ip shouldBe "203.0.113.9"
            e.deviceFingerprintHash shouldBe "fp-le"
            // The identifier is the HASHED provider sub, never the raw subject.
            e.identifierHash shouldBe sha256Hex(sub)
        }
    }

    "a non-IP clientIp ('unknown') is sanitized to NULL — the row is recorded, not dropped" {
        // Regression guard: call.clientIp can be a non-literal (the "unknown" sentinel in
        // production, the test engine's "localhost" here); without sanitization the `?::inet`
        // cast throws and (fail-soft) drops the whole row. The recorder must store NULL
        // instead so the login-history still persists.
        val sub = "google-le-badip"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            client.post("/api/v1/auth/signin") {
                // Not an IP literal, so the ladder skips it and lands on the test engine's
                // remoteAddress "localhost" — also a non-IP clientIp (#530).
                header("CF-Connecting-IP", "unknown")
                contentType(ContentType.Application.Json)
                setBody(SignInRequest(provider = "google", idToken = "ok"))
            }
            events.recorded shouldHaveSize 1 // recorded, NOT dropped
            events.recorded.single().ip shouldBe null // the non-IP literal is sanitized away
        }
    }

    "a successful refresh records a refresh login event (stored provider identifier)" {
        val sub = "google-le-refresh"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()
            client.post("/api/v1/auth/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(refreshToken = signin.refreshToken, deviceFingerprintHash = "fp-r"))
            }
            events.recorded shouldHaveSize 2
            val refresh = events.recorded.last()
            refresh.eventType shouldBe LoginEventType.REFRESH
            refresh.deviceFingerprintHash shouldBe "fp-r"
            // On refresh the identifier is looked up from the stored user row (google_id_hash).
            refresh.identifierHash shouldBe sha256Hex(sub)
        }
    }

    "a rejected sign-in (unknown user) records no login event" {
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(), StaticVerifier("google-le-unknown"), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            client.post("/api/v1/auth/signin") {
                contentType(ContentType.Application.Json)
                setBody(SignInRequest(provider = "google", idToken = "ok"))
            }
            events.recorded.shouldBeEmpty()
        }
    }

    "a failing login-event insert breaks neither sign-in nor refresh (fail-soft, both call sites)" {
        val sub = "google-le-failsoft"
        val user = userRow(googleIdHash = sha256Hex(sub))
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), InMemoryLoginEvents(failing = true)) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val response =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }
            // The swallowed insert error does not fail the sign-in response.
            response.status shouldBe HttpStatusCode.OK
            val signin: TokenPairResponse = response.body()
            val refreshResp =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            // ...nor the refresh response.
            refreshResp.status shouldBe HttpStatusCode.OK
        }
    }

    "login events are recorded regardless of analytics consent (security-purpose, UU-PDP)" {
        // The recorder never reads analytics_consent — login history is essential
        // security/anti-abuse data collected under legitimate-interest, so collection
        // is unconditional. This guards against a future regression that gates the
        // login_events write behind the opt-in analytics toggle.
        val sub = "google-le-consent"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val events = InMemoryLoginEvents()
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            client.post("/api/v1/auth/signin") {
                contentType(ContentType.Application.Json)
                setBody(SignInRequest(provider = "google", idToken = "ok"))
            }
            events.recorded shouldHaveSize 1
        }
    }

    "a denied refresh (account banned after sign-in) records no login event" {
        val sub = "google-le-denied-refresh"
        val user = userRow(googleIdHash = sha256Hex(sub))
        val users = InMemoryUsers(listOf(user))
        val events = InMemoryLoginEvents()
        setup(users, StaticVerifier(sub), events) { _ ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()
            events.recorded shouldHaveSize 1 // the sign-in recorded one event
            // Ban the account, then attempt refresh → denied 403, which must write NO event.
            users.rows[user.id] = users.rows[user.id]!!.copy(isBanned = true, suspendedUntil = null)
            val resp =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            resp.status shouldBe HttpStatusCode.Forbidden
            events.recorded shouldHaveSize 1 // unchanged — the denied refresh recorded nothing
        }
    }

    "refresh reuse after the overlap logs security.token_reuse_detected without token material (#673)" {
        val sub = "google-refresh-reuse"
        val user = userRow(googleIdHash = sha256Hex(sub))
        setup(InMemoryUsers(listOf(user)), StaticVerifier(sub)) { tokens ->
            val client = createClient { install(ClientCN) { json() } }
            val signin: TokenPairResponse =
                client.post("/api/v1/auth/signin") {
                    contentType(ContentType.Application.Json)
                    setBody(SignInRequest(provider = "google", idToken = "ok"))
                }.body()

            suspend fun refresh(userAgent: String? = null) =
                client.post("/api/v1/auth/refresh") {
                    contentType(ContentType.Application.Json)
                    userAgent?.let { header(HttpHeaders.UserAgent, it) }
                    setBody(RefreshRequest(refreshToken = signin.refreshToken))
                }
            val logger = LoggerFactory.getLogger("id.nearyou.app.auth.routes.AuthRoutes") as LogbackLogger
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            logger.addAppender(appender)
            val forgedUa = "nearyou-test\t\" user_id=forged\\" + "x".repeat(300)
            val used =
                try {
                    refresh().status shouldBe HttpStatusCode.OK
                    // A replay inside the 30 s overlap is not reuse, so it logs nothing.
                    refresh().status shouldBe HttpStatusCode.OK
                    appender.list.none { it.formattedMessage.contains("security.token_reuse_detected") } shouldBe true
                    // The rotation marked the sign-in token used; move that use past the 30 s overlap.
                    val usedRow = tokens.rows.values.single { it.usedAt != null }
                    tokens.rows[usedRow.id] = usedRow.copy(usedAt = usedRow.usedAt!!.minusSeconds(60))
                    val replay = refresh(forgedUa)
                    replay.status shouldBe HttpStatusCode.Unauthorized
                    replay.bodyAsText() shouldContain "token_reuse_detected"
                    usedRow
                } finally {
                    logger.detachAppender(appender)
                }

            val event = appender.list.single { it.formattedMessage.contains("event=security.token_reuse_detected") }
            event.level shouldBe Level.WARN
            val line = event.formattedMessage
            line shouldContain "user_id=${user.id} "
            line shouldContain "family_id=${used.familyId} "
            line shouldContain Regex("ip_hash=[0-9a-f]{16} ")
            // Control characters, quotes and backslashes stripped, then capped at 200 characters.
            line shouldEndWith "user_agent=\"${("nearyou-test user_id=forged" + "x".repeat(300)).take(200)}\""
            line shouldNotContain signin.refreshToken
            line shouldNotContain used.tokenHash
        }
    }
})
