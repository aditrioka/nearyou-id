package id.nearyou.app.admin.accountsecurity

import id.nearyou.app.admin.accountsecurity.SoftwarePasskey.Companion.b64
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import io.kotest.matchers.nulls.shouldNotBeNull
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource

/** Shared fixtures for the passkey suites: form posts, the pending ceremony, and the stored rows. */
object AccountSecurityTestSupport {
    const val PAGE = "/admin/security"
    const val LOGIN_IP = "203.0.113.25"
    const val LOGIN_AGENT = "passkey-login-test"

    suspend fun HttpClient.adminPage(
        token: String?,
        path: String = PAGE,
        htmx: Boolean = false,
    ): HttpResponse =
        get(path) {
            token?.let { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$it") }
            if (htmx) header("HX-Request", "true")
        }

    suspend fun HttpClient.adminPost(
        path: String,
        token: String,
        vararg fields: Pair<String, String>,
        csrf: Boolean = true,
        htmx: Boolean = true,
        clientIp: String? = null,
        userAgent: String? = null,
    ): HttpResponse =
        post(path) {
            header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token")
            if (htmx) header("HX-Request", "true")
            clientIp?.let { header("CF-Connecting-IP", it) }
            userAgent?.let { header(HttpHeaders.UserAgent, it) }
            contentType(ContentType.Application.FormUrlEncoded)
            val csrfField = if (csrf) listOf("_csrf" to AdminAuthTestSupport.csrfFor(token)) else emptyList()
            setBody((fields.toList() + csrfField).formUrlEncode())
        }

    // The two sign-in steps.

    suspend fun HttpClient.password(
        admin: AdminAuthTestSupport.SeededAdmin,
        password: String = admin.password,
        totp: String = "",
        ip: String = LOGIN_IP,
        fetchSite: String? = null,
    ): HttpResponse =
        post("/admin/login") {
            contentType(ContentType.Application.FormUrlEncoded)
            header("CF-Connecting-IP", ip)
            header(HttpHeaders.UserAgent, LOGIN_AGENT)
            fetchSite?.let { header("Sec-Fetch-Site", it) }
            setBody(listOf("email" to admin.email, "password" to password, "totp" to totp).formUrlEncode())
        }

    suspend fun HttpClient.passkey(
        challengeId: String,
        credential: String,
        ip: String = LOGIN_IP,
        fetchSite: String? = null,
        htmx: Boolean = false,
    ): HttpResponse =
        post("/admin/login/passkey") {
            contentType(ContentType.Application.FormUrlEncoded)
            header("CF-Connecting-IP", ip)
            header(HttpHeaders.UserAgent, LOGIN_AGENT)
            fetchSite?.let { header("Sec-Fetch-Site", it) }
            if (htmx) header("HX-Request", "true")
            setBody(listOf("challenge_id" to challengeId, "credential" to credential).formUrlEncode())
        }

    /** The WebAuthn options and challenge id a page carries, as `admin.js` reads them. */
    class Pending(val challengeId: String, val options: JsonObject) {
        val challenge: ByteArray = Base64.getUrlDecoder().decode(options["challenge"]!!.jsonPrimitive.content)
    }

    fun pendingIn(body: String): Pending {
        val options = Regex("data-options=\"([^\"]*)\"").find(body).shouldNotBeNull().groupValues[1]
        val challengeId = Regex("name=\"challenge_id\" value=\"([^\"]*)\"").find(body).shouldNotBeNull().groupValues[1]
        return Pending(challengeId, Json.parseToJsonElement(options.replace("&quot;", "\"").replace("&amp;", "&")).jsonObject)
    }

    suspend fun HttpClient.startRegistration(
        token: String,
        label: String = "Laptop",
    ): Pending = pendingIn(adminPost("$PAGE/passkeys/challenge", token, "label" to label).bodyAsText())

    suspend fun HttpClient.finishRegistration(
        token: String,
        challengeId: String,
        credentialJson: String,
        label: String = "Laptop",
    ): HttpResponse = adminPost("$PAGE/passkeys", token, "challenge_id" to challengeId, "label" to label, "credential" to credentialJson)

    suspend fun HttpClient.register(
        token: String,
        passkey: SoftwarePasskey = SoftwarePasskey(),
        label: String = "Laptop",
        origin: String = SoftwarePasskey.ORIGIN,
        rpId: String = SoftwarePasskey.RP_ID,
    ): SoftwarePasskey {
        val pending = startRegistration(token, label)
        finishRegistration(token, pending.challengeId, passkey.registrationJson(pending.challenge, origin, rpId), label)
        return passkey
    }

    /** A credential row that was not produced by a ceremony; the default key verifies nothing. */
    fun seedPasskey(
        ds: DataSource,
        adminId: UUID,
        label: String = "Seeded",
        credentialId: ByteArray = UUID.randomUUID().toString().toByteArray(),
        publicKey: ByteArray = byteArrayOf(0),
        signCount: Long = 0,
    ): UUID =
        ds.connection.use { conn ->
            conn.prepareStatement(
                """
                WITH flag AS (UPDATE admin_users SET webauthn_enrolled = TRUE WHERE id = ?)
                INSERT INTO admin_webauthn_credentials (admin_id, credential_id, public_key, sign_count, device_label)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setObject(2, adminId)
                ps.setBytes(3, credentialId)
                ps.setBytes(4, publicKey)
                ps.setLong(5, signCount)
                ps.setString(6, label)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getObject(1, UUID::class.java)
                }
            }
        }

    /** [passkey] as if its admin had registered it, so it can sign in. */
    fun seedPasskey(
        ds: DataSource,
        adminId: UUID,
        passkey: SoftwarePasskey,
        signCount: Long = 0,
    ): UUID = seedPasskey(ds, adminId, credentialId = passkey.credentialId, publicKey = passkey.coseKey(), signCount = signCount)

    class StoredRow(val id: UUID, val credentialId: ByteArray, val publicKey: ByteArray, val signCount: Long, val label: String?)

    fun storedPasskeys(
        ds: DataSource,
        adminId: UUID,
    ): List<StoredRow> =
        ds.connection.use { conn ->
            conn.prepareStatement(
                "SELECT id, credential_id, public_key, sign_count, device_label FROM admin_webauthn_credentials WHERE admin_id = ?",
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                StoredRow(
                                    rs.getObject(1, UUID::class.java),
                                    rs.getBytes(2),
                                    rs.getBytes(3),
                                    rs.getLong(4),
                                    rs.getString(5),
                                ),
                            )
                        }
                    }
                }
            }
        }

    /** One value from a query with one UUID parameter. */
    fun <T> DataSource.single(
        sql: String,
        id: UUID,
    ): T =
        connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs ->
                    rs.next()
                    @Suppress("UNCHECKED_CAST")
                    rs.getObject(1) as T
                }
            }
        }

    fun DataSource.run(
        sql: String,
        id: UUID,
    ) {
        connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
        }
    }

    fun enrolled(
        ds: DataSource,
        adminId: UUID,
    ): Boolean = ds.single("SELECT webauthn_enrolled FROM admin_users WHERE id = ?", adminId)

    fun challenges(
        ds: DataSource,
        adminId: UUID,
    ): Long = ds.single("SELECT count(*) FROM admin_webauthn_challenges WHERE admin_id = ?", adminId)

    /** `credentialId` as it appears in the rendered options. */
    val SoftwarePasskey.id64: String get() = credentialId.b64()
}
