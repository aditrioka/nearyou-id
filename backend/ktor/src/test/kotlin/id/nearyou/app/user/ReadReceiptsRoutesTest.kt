package id.nearyou.app.user

import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.infra.repo.JdbcUserRepository
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

/**
 * `chat-read-receipts` § "GET and PATCH /api/v1/user/read-receipts read and write the caller's switch": one test per
 * scenario, plus "The write targets only the caller". Real Postgres (V51), real JWT auth.
 */
@Tags("database")
class ReadReceiptsRoutesTest : StringSpec({

    val dataSource = autoClose(TestDb.runtimePool())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-read-receipts")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val repository = ReadReceiptsRepository(dataSource)

    fun seedUser(subscriptionStatus: String = "free"): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, subscription_status) " +
                    "VALUES (?, ?, 'Read Receipts Tester', ?, ?, ?)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "rr_$short")
                ps.setDate(3, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(4, "r${short.take(7)}")
                ps.setString(5, subscriptionStatus)
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun cleanup(vararg ids: UUID) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st -> ids.forEach { st.executeUpdate("DELETE FROM users WHERE id = '$it'") } }
        }
    }

    fun stored(userId: UUID): Boolean =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT read_receipts_enabled FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getBoolean(1)
                }
            }
        }

    fun setStored(
        userId: UUID,
        value: Boolean,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE users SET read_receipts_enabled = ? WHERE id = ?").use { ps ->
                ps.setBoolean(1, value)
                ps.setObject(2, userId)
                ps.executeUpdate()
            }
        }
    }

    suspend fun withRoutes(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) {
        testApplication {
            application {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
                install(Authentication) { configureUserJwt(keys, users, java.time.Instant::now) }
                readReceiptsRoutes(repository)
            }
            block(createClient {})
        }
    }

    suspend fun HttpClient.patchSwitch(
        jwt: String?,
        body: String,
    ): HttpResponse =
        patch("/api/v1/user/read-receipts") {
            if (jwt != null) header(HttpHeaders.Authorization, "Bearer $jwt")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    suspend fun HttpClient.getSwitch(jwt: String?): HttpResponse =
        get("/api/v1/user/read-receipts") { if (jwt != null) header(HttpHeaders.Authorization, "Bearer $jwt") }

    suspend fun HttpResponse.readReceipts(): Boolean =
        Json.parseToJsonElement(bodyAsText()).jsonObject["readReceipts"]!!.jsonPrimitive.boolean

    "Turning receipts off and on persists" {
        val (uid, jwt) = seedUser()
        try {
            withRoutes { client ->
                val off = client.patchSwitch(jwt, """{"readReceipts": false}""")
                off.status shouldBe HttpStatusCode.OK
                off.readReceipts() shouldBe false
                stored(uid) shouldBe false

                val on = client.patchSwitch(jwt, """{"readReceipts": true}""")
                on.status shouldBe HttpStatusCode.OK
                on.readReceipts() shouldBe true
                stored(uid) shouldBe true
            }
        } finally {
            cleanup(uid)
        }
    }

    "GET returns the stored switch" {
        val (uid, jwt) = seedUser()
        try {
            setStored(uid, false)
            withRoutes { client ->
                val resp = client.getSwitch(jwt)
                resp.status shouldBe HttpStatusCode.OK
                Json.parseToJsonElement(resp.bodyAsText()) shouldBe Json.parseToJsonElement("""{"readReceipts": false}""")
            }
        } finally {
            cleanup(uid)
        }
    }

    "A Free user may change the switch" {
        val (uid, jwt) = seedUser(subscriptionStatus = "free")
        try {
            withRoutes { client ->
                client.patchSwitch(jwt, """{"readReceipts": false}""").status shouldBe HttpStatusCode.OK
            }
            stored(uid) shouldBe false
        } finally {
            cleanup(uid)
        }
    }

    "Unauthenticated calls are rejected" {
        val (uid, _) = seedUser()
        try {
            withRoutes { client ->
                client.patchSwitch(null, """{"readReceipts": false}""").status shouldBe HttpStatusCode.Unauthorized
                client.getSwitch(null).status shouldBe HttpStatusCode.Unauthorized
            }
            stored(uid) shouldBe true
        } finally {
            cleanup(uid)
        }
    }

    "A malformed body is rejected" {
        val (uid, jwt) = seedUser()
        try {
            withRoutes { client ->
                for (body in listOf("{}", """{"readReceipts": "no"}""", "not json")) {
                    client.patchSwitch(jwt, body).status shouldBe HttpStatusCode.BadRequest
                }
            }
            stored(uid) shouldBe true
        } finally {
            cleanup(uid)
        }
    }

    "An oversized body is rejected" {
        val (uid, jwt) = seedUser()
        try {
            val body = """{"readReceipts":false,"_pad":"${"x".repeat(4096)}"}"""
            (body.toByteArray().size > 4096) shouldBe true
            withRoutes { client -> client.patchSwitch(jwt, body).status shouldBe HttpStatusCode.PayloadTooLarge }
            stored(uid) shouldBe true
        } finally {
            cleanup(uid)
        }
    }

    "The switch routes are not rate-limited" {
        val (uid, jwt) = seedUser()
        try {
            withRoutes { client ->
                repeat(30) { i -> client.patchSwitch(jwt, """{"readReceipts": ${i % 2 == 0}}""").status shouldBe HttpStatusCode.OK }
                repeat(30) { client.getSwitch(jwt).status shouldBe HttpStatusCode.OK }
            }
        } finally {
            cleanup(uid)
        }
    }

    "The write targets only the caller" {
        val (caller, jwt) = seedUser()
        val (other, _) = seedUser()
        try {
            withRoutes { client -> client.patchSwitch(jwt, """{"readReceipts": false}""").status shouldBe HttpStatusCode.OK }
            stored(caller) shouldBe false
            stored(other) shouldBe true
            // A user id in the body is not read: a write that names the other user still lands on the caller only.
            withRoutes { client ->
                client.patchSwitch(jwt, """{"readReceipts": false, "userId": "$other", "user_id": "$other"}""").status shouldBe
                    HttpStatusCode.OK
            }
            stored(other) shouldBe true
        } finally {
            cleanup(caller, other)
        }
    }
})
