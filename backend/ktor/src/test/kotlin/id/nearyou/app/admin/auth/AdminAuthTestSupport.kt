package id.nearyou.app.admin.auth

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import dev.samstevens.totp.code.DefaultCodeGenerator
import dev.samstevens.totp.code.HashingAlgorithm
import id.nearyou.app.TestDb
import id.nearyou.app.admin.AdminStaticAssets
import id.nearyou.app.admin.admin
import id.nearyou.app.common.AppJson
import id.nearyou.app.common.installAppStatusPages
import id.nearyou.app.common.installCallLogging
import id.nearyou.app.common.installRequestBodyLimit
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.infra.redis.NoOpRateLimiter
import id.nearyou.app.infra.remoteconfig.NoOpRemoteConfigPublisher
import id.nearyou.app.infra.remoteconfig.RemoteConfigPublisher
import io.ktor.client.HttpClient
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.sync.Semaphore
import org.apache.commons.codec.binary.Base32
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource

/**
 * Shared fixtures + helpers for the `admin-login-argon2-totp` integration
 * tests (S11). Centralizes the DataSource, the fixed AES key, admin/session
 * seeding, TOTP code generation, cookie parsing, and the testApplication
 * wiring so each spec file maps cleanly to its requirement without
 * duplicating boilerplate.
 *
 * All DB-backed specs are tagged `database` so CI excludes them by default;
 * run locally with the standard `DB_URL` / `DB_USER` / `DB_PASSWORD` env
 * vars (defaults match Docker Compose dev Postgres at `localhost:5433`).
 */
object AdminAuthTestSupport {
    /**
     * Fixed AES-256 key for the test admin TOTP-secret encryption. NOT a
     * real secret — only used in tests. The production key is sourced via
     * `secretKey(env, "admin-totp-secret-aes-key")` (spec Req "Key is
     * sourced via secretKey helper, not a hardcoded constant" is verified
     * by AdminAuthConstantTimeScanTest, which asserts no such literal lives
     * outside test fixtures).
     */
    val FIXED_AES_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }

    /** Fixed HMAC key for the test CSRF derivation. NOT a real secret. */
    val FIXED_CSRF_HMAC_KEY: ByteArray = ByteArray(32) { (it + 101).toByte() }

    /** Deployment-env name wired into admin() under test — rendered uppercased as the env chip. */
    const val TEST_ENVIRONMENT_NAME = "test"

    /** A `<script>` tag WITHOUT a `src=` attribute — i.e. an inline script, which the
     *  panel's CSP `script-src 'self'` would block (#531). Matches in rendered HTML
     *  and in template sources alike. */
    val INLINE_SCRIPT_TAG = Regex("""<script(?![^>]*\ssrc=)[^>]*>""")

    /** The content-versioned `/admin/static/` URL of each template asset (#671). */
    val ASSET_URLS: Map<String, String> = AdminStaticAssets.load().urls

    /** The vendored panel script tag every admin page loads. */
    val ADMIN_JS_TAG = "<script src=\"${ASSET_URLS.getValue("admin.js")}\" defer></script>"

    /** The vendored htmx script tag every admin page loads before [ADMIN_JS_TAG]. */
    val HTMX_JS_TAG = "<script src=\"${ASSET_URLS.getValue("htmx.min.js")}\" defer></script>"

    private val secureRandom = SecureRandom()
    private val base32 = Base32()
    private val totpGenerator = DefaultCodeGenerator(HashingAlgorithm.SHA1, TotpVerifier.DIGITS)

    fun hikari(): HikariDataSource {
        val url = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
        val user = System.getenv("DB_USER") ?: "postgres"
        val password = System.getenv("DB_PASSWORD") ?: "postgres"
        return HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = 4
                initializationFailTimeout = -1
            },
        )
    }

    /** A 20-byte random TOTP secret. */
    fun randomTotpSecret(): ByteArray = ByteArray(20).also { secureRandom.nextBytes(it) }

    /** The current valid 6-digit code for [secret] (current 30s step). */
    fun currentTotpCode(secret: ByteArray): String {
        val step = (System.currentTimeMillis() / 1000) / TotpVerifier.TIME_PERIOD_SECONDS
        return totpGenerator.generate(base32.encodeAsString(secret), step)
    }

    /**
     * Seed an `admin_users` row. Returns the [SeededAdmin] (UUID + plaintext
     * password + raw TOTP secret bytes) so the caller can drive the login
     * flow. The password is hashed with the production [PasswordHasher]; the
     * TOTP secret is AES-256-GCM-encrypted with [FIXED_AES_KEY] + the admin
     * UUID AAD, matching what the bootstrap script produces.
     */
    fun seedAdmin(
        dataSource: DataSource,
        email: String = "oka+${UUID.randomUUID().toString().take(8)}@nearyou.id",
        password: String = "correct horse battery staple",
        totpSecret: ByteArray? = randomTotpSecret(),
        isActive: Boolean = true,
        role: String = "owner",
    ): SeededAdmin {
        val id = UUID.randomUUID()
        val passwordHash = PasswordHasher.hash(password)
        val encryptedSecret =
            totpSecret?.let {
                AesGcmCipher.encrypt(it, FIXED_AES_KEY, AesGcmCipher.adminUuidAsBytes(id))
            }
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_users (
                    id, email, display_name, password_hash, totp_secret_encrypted, role, is_active
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, email)
                ps.setString(3, "Test Admin")
                ps.setString(4, passwordHash)
                ps.setBytes(5, encryptedSecret)
                ps.setString(6, role)
                ps.setBoolean(7, isActive)
                ps.executeUpdate()
            }
        }
        return SeededAdmin(id, email, password, totpSecret)
    }

    /**
     * Seed an `admin_sessions` row directly with controlled timestamps and
     * return the plaintext session token (to be sent as the cookie). The
     * `csrf_token_hash` is computed to match what the login flow would
     * store: `SHA-256(deriveCsrfFromSessionToken(sessionToken, FIXED_CSRF_HMAC_KEY))`.
     */
    fun seedSession(
        dataSource: DataSource,
        adminId: UUID,
        expiresAt: Instant = Instant.now().plusSeconds(8 * 3600),
        lastActiveAt: Instant = Instant.now(),
        revokedAt: Instant? = null,
        ip: String = "127.0.0.1",
        // null → the DB's NOW() (admin-account-management's "last sign-in" reads it).
        createdAt: Instant? = null,
        userAgent: String? = null,
    ): String {
        val sessionToken = generateOpaqueToken()
        val sessionTokenHash = HashUtil.sha256Hex(sessionToken)
        val csrfTokenHash =
            HashUtil.sha256Hex(HashUtil.deriveCsrfFromSessionToken(sessionToken, FIXED_CSRF_HMAC_KEY))
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO admin_sessions (
                    admin_id, session_token_hash, csrf_token_hash, ip,
                    created_at, last_active_at, expires_at, revoked_at, user_agent
                ) VALUES (?, ?, ?, ?::inet, COALESCE(?, NOW()), ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.setString(2, sessionTokenHash)
                ps.setString(3, csrfTokenHash)
                ps.setString(4, ip)
                if (createdAt != null) {
                    ps.setTimestamp(5, Timestamp.from(createdAt))
                } else {
                    ps.setNull(5, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                }
                ps.setObject(6, Timestamp.from(lastActiveAt))
                ps.setObject(7, Timestamp.from(expiresAt))
                ps.setObject(8, revokedAt?.let { Timestamp.from(it) })
                ps.setString(9, userAgent)
                ps.executeUpdate()
            }
        }
        return sessionToken
    }

    private fun generateOpaqueToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** The opening tag of an outcome message (`outcome-message.peb`): success, and refusal or failure. */
    const val OUTCOME_GREEN = "<p class=\"outcome-message\" role=\"status\">"
    const val OUTCOME_NEUTRAL = "<p class=\"outcome-message muted\" role=\"status\">"

    /** Derive the plaintext CSRF token a session cookie value implies. */
    fun csrfFor(sessionToken: String): String = HashUtil.deriveCsrfFromSessionToken(sessionToken, FIXED_CSRF_HMAC_KEY)

    // ---------------- DB query helpers ----------------

    fun countSessions(
        dataSource: DataSource,
        adminId: UUID,
    ): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT count(*) FROM admin_sessions WHERE admin_id = ?").use { ps ->
                ps.setObject(1, adminId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    /** `host(ip)` of every session row for [adminId]. */
    fun sessionIps(
        dataSource: DataSource,
        adminId: UUID,
    ): List<String?> =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT host(ip) FROM admin_sessions WHERE admin_id = ?").use { ps ->
                ps.setObject(1, adminId)
                ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
            }
        }

    fun sessionByTokenHash(
        dataSource: DataSource,
        sessionToken: String,
    ): SessionSnapshot? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, admin_id, session_token_hash, csrf_token_hash,
                       expires_at, last_active_at, revoked_at
                  FROM admin_sessions WHERE session_token_hash = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, HashUtil.sha256Hex(sessionToken))
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    SessionSnapshot(
                        id = rs.getObject("id", UUID::class.java),
                        adminId = rs.getObject("admin_id", UUID::class.java),
                        sessionTokenHash = rs.getString("session_token_hash"),
                        csrfTokenHash = rs.getString("csrf_token_hash"),
                        expiresAt = rs.getTimestamp("expires_at").toInstant(),
                        lastActiveAt = rs.getTimestamp("last_active_at").toInstant(),
                        revokedAt = rs.getTimestamp("revoked_at")?.toInstant(),
                    )
                }
            }
        }

    fun latestAuditRows(
        dataSource: DataSource,
        adminId: UUID,
    ): List<AuditSnapshot> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT action_type, target_type, target_id, reason, before_state::text AS bs,
                       after_state::text AS afs, ip, user_agent
                  FROM admin_actions_log WHERE admin_id = ? ORDER BY created_at DESC
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, adminId)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                AuditSnapshot(
                                    actionType = rs.getString("action_type"),
                                    targetType = rs.getString("target_type"),
                                    targetId = rs.getString("target_id"),
                                    reason = rs.getString("reason"),
                                    beforeState = rs.getString("bs"),
                                    afterState = rs.getString("afs"),
                                    ip = rs.getString("ip"),
                                    userAgent = rs.getString("user_agent"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    fun countAuditRows(
        dataSource: DataSource,
        adminId: UUID,
    ): Int = latestAuditRows(dataSource, adminId).size

    /** Clean up seeded rows for an admin (sessions + audit rows + the admin). */
    fun cleanupAdmin(
        dataSource: DataSource,
        adminId: UUID,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("DELETE FROM admin_sessions WHERE admin_id = ?").use { ps ->
                ps.setObject(1, adminId)
                ps.executeUpdate()
            }
            withAuditLogImmutabilityBypassed { owner ->
                owner.prepareStatement("DELETE FROM admin_actions_log WHERE admin_id = ?").use { ps ->
                    ps.setObject(1, adminId)
                    ps.executeUpdate()
                }
            }
            conn.prepareStatement("DELETE FROM admin_users WHERE id = ?").use { ps ->
                ps.setObject(1, adminId)
                ps.executeUpdate()
            }
        }
    }

    // ---------------- testApplication wiring ----------------

    /**
     * Boot a testApplication with the admin module wired against
     * [adminDataSource] + [FIXED_AES_KEY], and a non-redirect-following client so
     * 302s are observable. [aesKeyOverride] lets a test inject a different
     * key (e.g., to exercise wrong-key decryption).
     *
     * [adminDataSource] defaults to the scoped `admin_app` role ([AdminAppRole]),
     * mirroring production (#546): every admin route suite then proves
     * dev/scripts/admin-app-grants.sql covers what the admin module touches.
     * [dataSource] (the superuser test pool) backs the shared collaborators that run
     * on the main pool in production — the in-process CSAM takedown service.
     *
     * [csamMetadataEncryptor] lets the `admin-csam-detection-log` tests inject a
     * provisioned (or deliberately unprovisioned) `csam_detection_archive` decrypt key;
     * it defaults to a fail-soft null-key encryptor (the production pre-launch posture).
     * When provided, the SAME encryptor instance backs the in-process takedown service
     * the admin-manual takedown route invokes, so the archive blob and the decrypt path
     * agree on the key (design D1/D4).
     */
    suspend fun withAdminApp(
        dataSource: DataSource,
        adminDataSource: DataSource = AdminAppRole.dataSource,
        aesKeyOverride: (() -> ByteArray)? = null,
        clock: () -> Instant = Instant::now,
        remoteConfigPublisher: RemoteConfigPublisher = NoOpRemoteConfigPublisher,
        csamMetadataEncryptor: id.nearyou.app.moderation.csam.CsamMetadataEncryptor? = null,
        referralEntitlementGranter: id.nearyou.app.infra.revenuecatapi.ReferralEntitlementGranter =
            id.nearyou.app.infra.revenuecatapi.NoOpReferralEntitlementGranter,
        // The Data Export Queue trigger's producer seam (admin-data-export-queue). Default
        // null → the admin module's own no-op (SKIPPED) seam; a trigger route test injects a
        // real DataExportWorker so a `failed`/`pending` re-run reaches `ready`.
        dataExportProcessor: id.nearyou.app.account.DataExportSingleProcessor? = null,
        // Install the production StatusPages + global RequestBodyLimit (#545) in front of the
        // admin routes, so a transport-cap test hits the real route wiring. Off by default:
        // StatusPages would change how the other suites see exceptions.
        productionBodyLimit: Boolean = false,
        // The POST /admin/login throttle's limiter (#532). NoOp (always admits — the
        // fail-soft binding) so suites that log in many times stay unthrottled; the
        // throttle tests inject an InMemoryRateLimiter.
        loginRateLimiter: RateLimiter = NoOpRateLimiter(),
        // The login credential-check gate (#532 D11); null → the module's default.
        loginCredentialGate: Semaphore? = null,
        // The IP allowlist over /admin (admin-ip-allowlist); off, as production ships it.
        ipAllowlist: AdminIpAllowlist = AdminIpAllowlist.OFF,
        // `ktor.environment` (admin-account-management's create guard is an allowlist).
        environmentName: String = TEST_ENVIRONMENT_NAME,
        // The production per-request log line (CallLogging), for log-leak tests.
        callLogging: Boolean = false,
        // The dashboard health-check card's probe runner; the default (no checks) omits the card.
        readinessCheck: suspend () -> List<id.nearyou.app.health.HealthCheck> = { emptyList() },
        // `ADMIN_WEBAUTHN_ORIGIN`; null → the local default in [TEST_ENVIRONMENT_NAME].
        webauthnOrigin: String? = null,
        block: suspend ApplicationTestBuilder.(client: HttpClient) -> Unit,
    ) {
        testApplication {
            application {
                installTestClientIpDefault()
                if (callLogging) installCallLogging()
                if (productionBodyLimit) {
                    // The StatusPages envelope is a JSON map — production negotiates it via the
                    // global ContentNegotiation(AppJson).
                    install(ContentNegotiation) { json(AppJson) }
                    installAppStatusPages()
                    installRequestBodyLimit()
                }
                // The CSAM repo + takedown service run on the MAIN pool in production
                // (Application.kt passes the shared instances), so build them on [dataSource],
                // never on the admin_app pool. Default encryptor = the fail-soft null key.
                val csamEncryptor =
                    csamMetadataEncryptor ?: id.nearyou.app.moderation.csam.CsamMetadataEncryptor { null }
                val csamRepo = id.nearyou.app.moderation.csam.CsamRepository(dataSource)
                val csamService =
                    id.nearyou.app.moderation.csam.CsamDetectionService(
                        dataSource = dataSource,
                        dbDispatcher = kotlinx.coroutines.Dispatchers.IO,
                        csamRepository = csamRepo,
                        moderationQueueRepository = id.nearyou.app.infra.repo.JdbcModerationQueueRepository(),
                        encryptor = csamEncryptor,
                        auditLogger = id.nearyou.app.admin.auth.AdminAuditLogger(dataSource),
                    )
                val exportProcessor =
                    dataExportProcessor
                        ?: id.nearyou.app.account.DataExportSingleProcessor {
                            id.nearyou.app.account.DataExportProcessOutcome.SKIPPED
                        }
                admin(
                    dataSource = adminDataSource,
                    aesKeyProvider = aesKeyOverride ?: { FIXED_AES_KEY },
                    csrfHmacKeyProvider = { FIXED_CSRF_HMAC_KEY },
                    environmentName = environmentName,
                    loginRateLimiter = loginRateLimiter,
                    ipAllowlist = ipAllowlist,
                    loginCredentialGate = loginCredentialGate ?: Semaphore(AdminLoginRoutes.CREDENTIAL_CHECK_PERMITS),
                    remoteConfigPublisher = remoteConfigPublisher,
                    privacyFlipsClock = clock,
                    referralEntitlementGranter = referralEntitlementGranter,
                    csamRepository = csamRepo,
                    csamMetadataEncryptor = csamEncryptor,
                    csamDetectionService = csamService,
                    dataExportProcessor = exportProcessor,
                    readinessCheck = readinessCheck,
                    webauthnOrigin = webauthnOrigin,
                )
            }
            val client = createClient { followRedirects = false }
            block(client)
        }
    }

    /**
     * Parse the value of a `__Host-admin_session` Set-Cookie header. Returns
     * the cookie value (between `=` and the first `;`), or null if the
     * header doesn't set that cookie.
     */
    fun parseSessionCookieValue(setCookieHeaders: List<String>): String? {
        val header =
            setCookieHeaders.firstOrNull { it.startsWith("${AdminAuthProvider.COOKIE_NAME}=") }
                ?: return null
        val afterEquals = header.substringAfter("${AdminAuthProvider.COOKIE_NAME}=")
        return afterEquals.substringBefore(";")
    }

    /**
     * Install a test-only plugin that pre-seeds the `ClientIp` request
     * attribute to a valid INET (`127.0.0.1`) WHEN no `CF-Connecting-IP`
     * header is present. testApplication's `remoteAddress` is `"localhost"`
     * (not INET-valid; the write sites would sanitize it to the sentinel / NULL),
     * and the production `ClientIpExtractorPlugin` isn't installed by `admin()`,
     * so `call.clientIp` resolves through the plugin-less accessor (unset mode). By pre-seeding only when the CF header
     * is absent, tests that assert IP propagation (sending their own
     * `CF-Connecting-IP: 1.2.3.4`) still resolve from the header — no
     * production code changes, no `DefaultRequest` header-append artifact.
     */
    private fun io.ktor.server.application.Application.installTestClientIpDefault() {
        install(
            io.ktor.server.application.createApplicationPlugin("TestClientIpDefault") {
                onCall { call ->
                    val hasCfHeader = !call.request.headers["CF-Connecting-IP"].isNullOrBlank()
                    if (!hasCfHeader && !call.attributes.contains(id.nearyou.app.common.ClientIpAttributeKey)) {
                        call.attributes.put(id.nearyou.app.common.ClientIpAttributeKey, "127.0.0.1")
                    }
                }
            },
        )
    }

    data class SeededAdmin(
        val id: UUID,
        val email: String,
        val password: String,
        val totpSecret: ByteArray?,
    )

    data class SessionSnapshot(
        val id: UUID,
        val adminId: UUID,
        val sessionTokenHash: String,
        val csrfTokenHash: String,
        val expiresAt: Instant,
        val lastActiveAt: Instant,
        val revokedAt: Instant?,
    )

    data class AuditSnapshot(
        val actionType: String,
        val targetType: String?,
        val targetId: String?,
        val reason: String?,
        val beforeState: String?,
        val afterState: String?,
        val ip: String?,
        val userAgent: String?,
    )
}

/**
 * Install a `NOT VALID CHECK` [constraintName] on [table] enforcing [checkExpr] for the duration of
 * [block], then drop it. NOT VALID skips existing rows but enforces new INSERTs — the DB-layer
 * fault-injection the admin repository tests use to prove a mid-transaction write failure rolls back the
 * whole action (the repository SQL has no app-level injection seam). Shared by the user-moderation,
 * report-resolution, username-oversight, appeal-review, and suspension-unban-worker specs.
 */
inline fun withFailingConstraint(
    table: String,
    constraintName: String,
    checkExpr: String,
    block: () -> Unit,
) {
    // ALTER TABLE needs the owner: the migrator, not the suite DB_USER (main_app in CI, #657).
    TestDb.migratorConnection().use { conn ->
        conn.createStatement().use { st ->
            st.execute("ALTER TABLE $table ADD CONSTRAINT $constraintName CHECK ($checkExpr) NOT VALID")
        }
    }
    try {
        block()
    } finally {
        TestDb.migratorConnection().use { conn ->
            conn.createStatement().use { st ->
                st.execute("ALTER TABLE $table DROP CONSTRAINT IF EXISTS $constraintName")
            }
        }
    }
}
