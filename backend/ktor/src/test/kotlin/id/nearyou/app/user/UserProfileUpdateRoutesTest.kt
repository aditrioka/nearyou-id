package id.nearyou.app.user

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.common.AppJson
import id.nearyou.app.common.installAppStatusPages
import id.nearyou.app.core.domain.ratelimit.InMemoryRateLimiter
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.infra.repo.JdbcUserRepository
import id.nearyou.app.moderation.ModerationList
import id.nearyou.app.moderation.ModerationListLoader
import id.nearyou.app.moderation.TextModerator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.sql.Connection
import java.sql.Date
import java.sql.SQLException
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

private fun hikari(): HikariDataSource {
    val url = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
    val user = System.getenv("DB_USER") ?: "postgres"
    val password = System.getenv("DB_PASSWORD") ?: "postgres"
    val config =
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            // Frugal pool + autoClose (PR #157 CI connection budget).
            maximumPoolSize = 2
            minimumIdle = 0
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

private class ProfileTextListLoader(
    private val profanity: List<String> = listOf("kasar"),
    private val uuIte: List<String> = listOf("sentsara1", "sentsara2", "sentsara3"),
    private val threshold: Int = 3,
) : ModerationListLoader {
    override fun load(list: ModerationList): List<String> =
        when (list) {
            ModerationList.ProfanityList -> profanity
            ModerationList.UuIteList -> uuIte
        }

    override fun loadThreshold(): Int = threshold
}

/** `profile-edit` — `PATCH /api/v1/user/profile` against a real DB + the production StatusPages. */
@Tags("database")
class UserProfileUpdateRoutesTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-profile-edit")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val service =
        UserProfileUpdateService(
            repository = UserProfileUpdateRepository(dataSource),
            contentGuard = ContentLengthGuard(mapOf("user.display_name" to 50, "user.bio" to 160)),
            textModerator = TextModerator(ProfileTextListLoader()),
            rateLimiter = InMemoryRateLimiter(),
        )

    data class Row(val displayName: String, val bio: String?)

    fun seedUser(
        displayName: String = "Raka",
        bio: String? = null,
    ): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, bio, date_of_birth, invite_code_prefix)
                VALUES (?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "pe_$short")
                ps.setString(3, displayName)
                ps.setString(4, bio)
                ps.setDate(5, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(6, "p${short.take(7)}")
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun cleanup(vararg ids: UUID) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                ids.forEach { st.executeUpdate("DELETE FROM users WHERE id = '$it'") }
            }
        }
    }

    fun row(userId: UUID): Row =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT display_name, bio FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    Row(rs.getString(1), rs.getString(2))
                }
            }
        }

    fun queueRowCount(userId: UUID): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM moderation_queue WHERE target_id = ?").use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    suspend fun withApp(
        svc: UserProfileUpdateService = service,
        block: suspend ApplicationTestBuilder.() -> Unit,
    ) {
        testApplication {
            application {
                // The production wire config, so the omitted-bio / unknown-key cases test the real setup.
                install(ContentNegotiation) { json(AppJson) }
                installAppStatusPages()
                install(Authentication) { configureUserJwt(keys, users, java.time.Instant::now) }
                userProfileUpdateRoutes(svc)
            }
            block()
        }
    }

    suspend fun ApplicationTestBuilder.patchProfile(
        jwt: String?,
        body: String,
    ): HttpResponse =
        client.patch("/api/v1/user/profile") {
            if (jwt != null) header(HttpHeaders.Authorization, "Bearer $jwt")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    fun JsonObject.errorCode(): String = this["error"]!!.jsonObject["code"]!!.jsonPrimitive.content

    "a valid save writes both fields and echoes them" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = null)
        try {
            withApp {
                val resp = patchProfile(jwt, """{"displayName":"Raka Pratama","bio":"Penyuka kopi"}""")
                resp.status shouldBe HttpStatusCode.OK
                val body = obj(resp.bodyAsText())
                body["displayName"]!!.jsonPrimitive.content shouldBe "Raka Pratama"
                body["bio"]!!.jsonPrimitive.content shouldBe "Penyuka kopi"
            }
            row(uid) shouldBe Row("Raka Pratama", "Penyuka kopi")
        } finally {
            cleanup(uid)
        }
    }

    "an absent, null, or blank bio clears it" {
        val (uid, jwt) = seedUser(bio = "lama")
        try {
            withApp {
                for (payload in listOf(
                    """{"displayName":"Raka"}""",
                    """{"displayName":"Raka","bio":null}""",
                    """{"displayName":"Raka","bio":"   "}""",
                )) {
                    val resp = patchProfile(jwt, payload)
                    resp.status shouldBe HttpStatusCode.OK
                    obj(resp.bodyAsText()).containsKey("bio") shouldBe false
                    row(uid).bio shouldBe null
                    // Re-seed a bio so each variant proves it clears a stored value.
                    patchProfile(jwt, """{"displayName":"Raka","bio":"lama"}""").status shouldBe HttpStatusCode.OK
                }
            }
        } finally {
            cleanup(uid)
        }
    }

    "only the caller's row changes — a smuggled userId key is ignored" {
        val (uA, jA) = seedUser(displayName = "Anna")
        val (uB, _) = seedUser(displayName = "Budi", bio = "bio budi")
        try {
            withApp {
                patchProfile(jA, """{"displayName":"Anna Baru","bio":"x","userId":"$uB"}""")
                    .status shouldBe HttpStatusCode.OK
            }
            row(uA) shouldBe Row("Anna Baru", "x")
            row(uB) shouldBe Row("Budi", "bio budi")
        } finally {
            cleanup(uA, uB)
        }
    }

    "no token → 401 and no row changes" {
        val (uid, _) = seedUser(displayName = "Raka")
        try {
            withApp {
                patchProfile(null, """{"displayName":"Hacker"}""").status shouldBe HttpStatusCode.Unauthorized
            }
            row(uid).displayName shouldBe "Raka"
        } finally {
            cleanup(uid)
        }
    }

    "a blank display name → 400 content_empty, row unchanged" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                val resp = patchProfile(jwt, """{"displayName":"   ","bio":"halo"}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                obj(resp.bodyAsText()).errorCode() shouldBe "content_empty"
            }
            row(uid) shouldBe Row("Raka", null)
        } finally {
            cleanup(uid)
        }
    }

    "limits count code points, not UTF-16 units (50 emoji ok, 51 rejected)" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        val fifty = "😀".repeat(50)
        try {
            withApp {
                patchProfile(jwt, """{"displayName":"$fifty"}""").status shouldBe HttpStatusCode.OK
                row(uid).displayName.let { it.codePointCount(0, it.length) } shouldBe 50

                val resp = patchProfile(jwt, """{"displayName":"$fifty😀"}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                obj(resp.bodyAsText()).errorCode() shouldBe "content_too_long"
            }
            row(uid).displayName shouldBe fifty
        } finally {
            cleanup(uid)
        }
    }

    "an over-limit bio (161 code points) → 400 content_too_long, row unchanged" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                val resp = patchProfile(jwt, """{"displayName":"Raka Baru","bio":"${"b".repeat(161)}"}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                obj(resp.bodyAsText()).errorCode() shouldBe "content_too_long"
            }
            row(uid) shouldBe Row("Raka", null)
        } finally {
            cleanup(uid)
        }
    }

    "line breaks in the display name become spaces; bio control chars are sanitized" {
        val (uid, jwt) = seedUser()
        try {
            withApp {
                patchProfile(jwt, """{"displayName":"Raka\nPratama\t","bio":"baris1\r\nbaris2\u0007"}""")
                    .status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka Pratama", "baris1\nbaris2")
        } finally {
            cleanup(uid)
        }
    }

    "oversized → 413; missing or non-string displayName and non-JSON → 400 invalid_request; row unchanged" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = "tetap")
        try {
            withApp {
                val pad = "x".repeat(5000)
                patchProfile(jwt, """{"displayName":"Raka","_pad":"$pad"}""")
                    .status shouldBe HttpStatusCode.PayloadTooLarge

                for (payload in listOf("""{"bio":"x"}""", """{"displayName":123}""", "not json")) {
                    val resp = patchProfile(jwt, payload)
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe "invalid_request"
                }
            }
            row(uid) shouldBe Row("Raka", "tetap")
        } finally {
            cleanup(uid)
        }
    }

    "profanity in the display name → 400 moderated, keyword not echoed, no write, no queue row" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                val resp = patchProfile(jwt, """{"displayName":"si kasar","bio":null}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                val text = resp.bodyAsText()
                obj(text).errorCode() shouldBe "content_moderated_profanity"
                text shouldNotContain "kasar"
            }
            row(uid) shouldBe Row("Raka", null)
            queueRowCount(uid) shouldBe 0
        } finally {
            cleanup(uid)
        }
    }

    "a UU ITE flag in the bio is rejected, not soft-flagged" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                val resp =
                    patchProfile(jwt, """{"displayName":"Raka","bio":"sentsara1 sentsara2 sentsara3"}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                obj(resp.bodyAsText()).errorCode() shouldBe "content_moderated_profanity"
            }
            row(uid) shouldBe Row("Raka", null)
            queueRowCount(uid) shouldBe 0
        } finally {
            cleanup(uid)
        }
    }

    "clean text passes moderation → 200 and the row is updated" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                // One UU ITE keyword is under the threshold of 3 → Allow.
                patchProfile(jwt, """{"displayName":"Raka Santai","bio":"suka sentsara1"}""")
                    .status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka Santai", "suka sentsara1")
        } finally {
            cleanup(uid)
        }
    }
    "invisible format characters are removed: a zero-width keyword is caught, bidi controls and U+2028 do not survive" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                // ZWSP inside the profanity keyword would otherwise hide it from the matcher.
                val moderated = patchProfile(jwt, """{"displayName":"si ka\u200Bsar"}""")
                moderated.status shouldBe HttpStatusCode.BadRequest
                obj(moderated.bodyAsText()).errorCode() shouldBe "content_moderated_profanity"
                row(uid) shouldBe Row("Raka", null)

                // A right-to-left override and a line separator in the name; a paragraph separator run in the bio;
                // the ZWJ of an emoji sequence stays.
                patchProfile(jwt, """{"displayName":"Raka\u202E\u2028P","bio":"a\u2029\u2029\u2029b 👩\u200D💻"}""")
                    .status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka P", "a\n\nb 👩\u200D💻")
        } finally {
            cleanup(uid)
        }
    }

    "a display name of only zero-width characters is blank → 400 content_empty" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                val resp = patchProfile(jwt, """{"displayName":"\u200B\uFEFF\u200B"}""")
                resp.status shouldBe HttpStatusCode.BadRequest
                obj(resp.bodyAsText()).errorCode() shouldBe "content_empty"
            }
            row(uid) shouldBe Row("Raka", null)
        } finally {
            cleanup(uid)
        }
    }

    "the failed-save budget is 10 per sliding hour on a per-user hash-tagged key" {
        val id = UUID.randomUUID()
        UserProfileUpdateService.failedSaveKey(id) shouldBe "{scope:rate_profile_edit_fail}:{user:$id}"
        UserProfileUpdateService.DEFAULT_FAILED_SAVE_CAP shouldBe 10
        UserProfileUpdateService.DEFAULT_FAILED_SAVE_WINDOW shouldBe Duration.ofHours(1)
    }

    "a server fault in the write hands the slot back (it is not the caller's failure)" {
        val (uid, _) = seedUser(displayName = "Raka")
        val limiter = InMemoryRateLimiter()
        val down =
            object : DataSource by dataSource {
                override fun getConnection(): Connection = throw SQLException("db down")
            }
        val faulty =
            UserProfileUpdateService(
                repository = UserProfileUpdateRepository(down),
                contentGuard = ContentLengthGuard(mapOf("user.display_name" to 50, "user.bio" to 160)),
                textModerator = TextModerator(ProfileTextListLoader()),
                rateLimiter = limiter,
                failedSaveCap = 2,
            )
        val healthy =
            UserProfileUpdateService(
                repository = UserProfileUpdateRepository(dataSource),
                contentGuard = ContentLengthGuard(mapOf("user.display_name" to 50, "user.bio" to 160)),
                textModerator = TextModerator(ProfileTextListLoader()),
                rateLimiter = limiter,
                failedSaveCap = 2,
            )
        try {
            repeat(3) { shouldThrow<SQLException> { faulty.update(uid, "Raka $it", null) } }
            healthy.update(uid, "Raka P", null) shouldBe UserProfileUpdateService.Result.Saved("Raka P", null)
            row(uid) shouldBe Row("Raka P", null)
        } finally {
            cleanup(uid)
        }
    }

    "default-ignorable characters cannot hide a keyword or make a name look non-empty" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = "lama")
        try {
            withApp {
                // ZWJ (kept in stored text for emoji), CGJ, a variation selector and a Hangul filler inside the keyword.
                listOf("ka\u200Dsar", "ka\u034Fsar", "ka\uFE0Fsar", "ka\u3164sar").forEach { hidden ->
                    val resp = patchProfile(jwt, """{"displayName":"si $hidden"}""")
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe "content_moderated_profanity"
                }
                // Names made only of ZWJ / variation selectors / Hangul fillers are blank.
                listOf("\u200D\u200D", "\uFE0F", "\u3164\uFFA0", "\u200D \u200D").forEach { invisible ->
                    val resp = patchProfile(jwt, """{"displayName":"$invisible"}""")
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe "content_empty"
                }
                row(uid) shouldBe Row("Raka", "lama")
                // An invisible-only bio clears it, like a blank one.
                patchProfile(jwt, """{"displayName":"Raka","bio":"\u200D\u3164"}""").status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka", null)
        } finally {
            cleanup(uid)
        }
    }

    // A fresh user: failed saves keep their rate-limit slot, and the test above already spends 8 of 10.
    "a field with no visible character is empty whatever its length; U+2800 reads as blank (#686, #691)" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = "lama")
        try {
            withApp {
                // Braille pattern blanks (#691), then 51 Hangul fillers (over the 50 limit): content_empty, not too long.
                listOf("\u2800\u2800", "\u2800 \u2800", "\\u3164".repeat(51)).forEach { invisible ->
                    val resp = patchProfile(jwt, """{"displayName":"$invisible"}""")
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe "content_empty"
                }
                row(uid) shouldBe Row("Raka", "lama")
                // A bio of braille pattern blanks is no bio.
                patchProfile(jwt, """{"displayName":"Raka","bio":"\u2800\u2800"}""").status shouldBe HttpStatusCode.OK
                row(uid) shouldBe Row("Raka", null)
                // Over the 160 limit but invisible: still no bio, not content_too_long.
                patchProfile(jwt, """{"displayName":"Raka","bio":"lama"}""").status shouldBe HttpStatusCode.OK
                val fillers161 = "\\u3164".repeat(161)
                patchProfile(jwt, """{"displayName":"Raka","bio":"$fillers161"}""").status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka", null)
        } finally {
            cleanup(uid)
        }
    }

    "a reserved display name rejects the whole save with its own code" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = "lama")
        try {
            withApp {
                // The last two hide a ZWSP and a ZWJ inside the word.
                listOf("NearYou Official", "Akun Dihapus", "Ad\\u200Bmin", "Ad\\u200Dmin").forEach { name ->
                    val resp = patchProfile(jwt, """{"displayName":"$name","bio":"baru"}""")
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe "display_name_reserved"
                }
            }
            row(uid) shouldBe Row("Raka", "lama")
            queueRowCount(uid) shouldBe 0
        } finally {
            cleanup(uid)
        }
    }

    "the reserved-name check runs after the length guard and before moderation" {
        val (uid, jwt) = seedUser(displayName = "Raka", bio = "lama")
        try {
            withApp {
                listOf(
                    "Admin ${"x".repeat(50)}" to "content_too_long",
                    "Admin kasar" to "display_name_reserved",
                ).forEach { (name, code) ->
                    val resp = patchProfile(jwt, """{"displayName":"$name","bio":"baru"}""")
                    resp.status shouldBe HttpStatusCode.BadRequest
                    obj(resp.bodyAsText()).errorCode() shouldBe code
                }
            }
            row(uid) shouldBe Row("Raka", "lama")
        } finally {
            cleanup(uid)
        }
    }

    "a user who already has a reserved name can still change the bio, but not move to another reserved name" {
        val (uid, jwt) = seedUser(displayName = "Admin Toko", bio = null)
        try {
            withApp {
                patchProfile(jwt, """{"displayName":"Admin Toko","bio":"Buka jam 8"}""").status shouldBe HttpStatusCode.OK
                row(uid) shouldBe Row("Admin Toko", "Buka jam 8")

                val renamed = patchProfile(jwt, """{"displayName":"Admin Toko Baru","bio":"Buka jam 9"}""")
                renamed.status shouldBe HttpStatusCode.BadRequest
                obj(renamed.bodyAsText()).errorCode() shouldBe "display_name_reserved"
            }
            row(uid) shouldBe Row("Admin Toko", "Buka jam 8")
        } finally {
            cleanup(uid)
        }
    }

    "reserved words in the bio are allowed" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        try {
            withApp {
                patchProfile(jwt, """{"displayName":"Raka","bio":"Admin NearYou fans"}""").status shouldBe HttpStatusCode.OK
            }
            row(uid) shouldBe Row("Raka", "Admin NearYou fans")
        } finally {
            cleanup(uid)
        }
    }

    "a reserved name spends a failed-save slot; a server fault while reading the stored name does not" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        val limiter = InMemoryRateLimiter()

        fun capped(source: DataSource) =
            UserProfileUpdateService(
                repository = UserProfileUpdateRepository(source),
                contentGuard = ContentLengthGuard(mapOf("user.display_name" to 50, "user.bio" to 160)),
                textModerator = TextModerator(ProfileTextListLoader()),
                rateLimiter = limiter,
                failedSaveCap = 1,
            )
        val down =
            object : DataSource by dataSource {
                override fun getConnection(): Connection = throw SQLException("db down")
            }
        try {
            // A reserved name reads the stored name first, so the fault is in the read and not in the write.
            repeat(2) { shouldThrow<SQLException> { capped(down).update(uid, "Admin", null) } }
            withApp(capped(dataSource)) {
                patchProfile(jwt, """{"displayName":"Raka P"}""").status shouldBe HttpStatusCode.OK

                val reserved = patchProfile(jwt, """{"displayName":"Admin"}""")
                reserved.status shouldBe HttpStatusCode.BadRequest
                obj(reserved.bodyAsText()).errorCode() shouldBe "display_name_reserved"
                val limited = patchProfile(jwt, """{"displayName":"Raka Pratama"}""")
                limited.status shouldBe HttpStatusCode.TooManyRequests
                obj(limited.bodyAsText()).errorCode() shouldBe "rate_limited"
            }
            row(uid) shouldBe Row("Raka P", null)
        } finally {
            cleanup(uid)
        }
    }

    "failed saves are capped (429 + Retry-After) and a success hands its slot back" {
        val (uid, jwt) = seedUser(displayName = "Raka")
        val capped =
            UserProfileUpdateService(
                repository = UserProfileUpdateRepository(dataSource),
                contentGuard = ContentLengthGuard(mapOf("user.display_name" to 50, "user.bio" to 160)),
                textModerator = TextModerator(ProfileTextListLoader()),
                rateLimiter = InMemoryRateLimiter(),
                failedSaveCap = 2,
            )
        try {
            withApp(capped) {
                // Successes never consume the budget.
                repeat(3) { n ->
                    patchProfile(jwt, """{"displayName":"Raka $n"}""").status shouldBe HttpStatusCode.OK
                }
                // Two failures (moderation + length) fill it…
                val moderated = patchProfile(jwt, """{"displayName":"si kasar"}""")
                moderated.status shouldBe HttpStatusCode.BadRequest
                obj(moderated.bodyAsText()).errorCode() shouldBe "content_moderated_profanity"
                val tooLong = patchProfile(jwt, """{"displayName":"${"x".repeat(51)}"}""")
                tooLong.status shouldBe HttpStatusCode.BadRequest
                obj(tooLong.bodyAsText()).errorCode() shouldBe "content_too_long"
                // …and the next attempt, even a clean one, is refused before any check runs.
                val limited = patchProfile(jwt, """{"displayName":"Raka Pratama"}""")
                limited.status shouldBe HttpStatusCode.TooManyRequests
                val retryAfter = limited.headers[HttpHeaders.RetryAfter]!!.toLong()
                (retryAfter in 1L..3600L) shouldBe true
                obj(limited.bodyAsText()).errorCode() shouldBe "rate_limited"
            }
            row(uid) shouldBe Row("Raka 2", null)
        } finally {
            cleanup(uid)
        }
    }

    "the write skips a tombstoned row (a save racing the hard-delete worker)" {
        val (uid, _) = seedUser(displayName = "Raka", bio = "lama")
        try {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "UPDATE users SET deleted_at = NOW(), display_name = 'Akun Dihapus', bio = NULL WHERE id = ?",
                ).use { ps ->
                    ps.setObject(1, uid)
                    ps.executeUpdate()
                }
            }
            UserProfileUpdateRepository(dataSource).updateProfileText(uid, "Raka", "lama") shouldBe false
            // The service answers AccountGone (the route maps it to 401 token_revoked) and writes nothing.
            service.update(uid, "Raka", "lama") shouldBe UserProfileUpdateService.Result.AccountGone
            row(uid) shouldBe Row("Akun Dihapus", null)
        } finally {
            cleanup(uid)
        }
    }
})
