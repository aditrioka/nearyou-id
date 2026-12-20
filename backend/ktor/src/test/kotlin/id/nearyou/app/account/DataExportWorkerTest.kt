package id.nearyou.app.account

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.admin.auth.withAuditLogImmutabilityBypassed
import id.nearyou.app.infra.oidc.GoogleOidcTokenVerifier
import id.nearyou.app.infra.r2.ObjectStore
import id.nearyou.app.infra.r2.ObjectStoreUnconfiguredException
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.resend.EmailSender
import id.nearyou.app.infra.resend.EmailTemplate
import id.nearyou.app.infra.resend.SendResult
import id.nearyou.app.internal.TEST_OIDC_PRINCIPAL
import id.nearyou.app.notifications.DbNotificationEmitter
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.sql.Date
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import ch.qos.logback.classic.Logger as LogbackLogger
import kotlin.time.Duration as KtDuration

private fun hikari(): HikariDataSource {
    val config =
        HikariConfig().apply {
            jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
            username = System.getenv("DB_USER") ?: "postgres"
            password = System.getenv("DB_PASSWORD") ?: "postgres"
            // 4 conns: the concurrency scenario runs two worker invocations in parallel.
            maximumPoolSize = 4
            initializationFailTimeout = -1
        }
    return HikariDataSource(config)
}

/**
 * Records puts and deletes; presigns a deterministic URL. Optionally throws on put (fail-soft
 * case a) or on presign (an uploaded archive whose request then fails).
 */
private class CapturingObjectStore(
    private val throwOnPut: Boolean = false,
    private val configured: Boolean = true,
    private val throwOnPresign: Boolean = false,
    private val throwOnDelete: Boolean = false,
) : ObjectStore {
    val puts = ConcurrentHashMap<String, ByteArray>()
    val putCount = AtomicInteger(0)
    val deletes = java.util.concurrent.CopyOnWriteArrayList<String>()

    override fun isConfigured(): Boolean = configured

    override suspend fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        if (throwOnPut) {
            if (configured) throw RuntimeException("simulated upload failure") else throw ObjectStoreUnconfiguredException()
        }
        putCount.incrementAndGet()
        puts[key] = bytes
    }

    override suspend fun presignedGetUrl(
        key: String,
        ttl: KtDuration,
    ): String {
        if (throwOnPresign) throw RuntimeException("simulated presign failure")
        return "https://fake.r2.example/$key?sig=test"
    }

    override suspend fun delete(key: String) {
        deletes += key
        if (throwOnDelete) throw RuntimeException("simulated delete failure")
    }
}

/** Records sends; optionally fails (fail-soft case b). */
private class RecordingEmailSender(
    private val outcome: SendResult = SendResult.Sent("msg-test"),
) : EmailSender {
    data class Sent(val to: String, val template: EmailTemplate, val idempotencyKey: String)

    val sends = mutableListOf<Sent>()

    override fun isConfigured(): Boolean = outcome !is SendResult.Skipped

    override suspend fun send(
        to: String,
        template: EmailTemplate,
        idempotencyKey: String,
    ): SendResult {
        sends += Sent(to, template, idempotencyKey)
        return outcome
    }
}

/**
 * DB-tagged worker tests (capability `account-data-export`, Phase 7). Uses a FAKE
 * [ObjectStore] (deterministic URL, captured bytes) + FAKE [EmailSender] (records sends) so
 * NO real R2/Resend is hit; the notification + status writes go to the real DB.
 *
 *  - 8.5 / 8.9 happy path: pending → ready + r2_object_key + download_expires_at ≈ now+24h +
 *    a `data_export_ready` notification row (body_data {signed_url, expires_at}, NULL target) +
 *    exactly one email sent.
 *  - 8.6 concurrency: two parallel invocations over one pending request → exactly one processes.
 *  - 8.7 fail-soft (a) ObjectStore throws → status=failed + attempt_count≥1, no ready/notification/email.
 *  - 8.7 fail-soft (b) upload OK but EmailSender fails → stays READY (notification emitted), NOT reverted.
 *  - 8.8 scope matrix: unzip the captured archive — canonical Included categories present; chat
 *    sent+received with the peer HASHED (raw peer id/username absent, HMAC present); posts carry
 *    own actual_location; out-of-scope categories absent; shadow-ban stealth; no other user's data.
 */
@Tags("database")
class DataExportWorkerTest : StringSpec({

    val dataSource = hikari()
    val gatherRepo = DataExportGatherRepository(dataSource, PeerIdHasher.fromSecret(null))
    val archiveService = DataExportArchiveService()
    val requestRepo = DataExportRequestRepository(dataSource)
    val notificationEmitter = DbNotificationEmitter(JdbcNotificationRepository(dataSource))

    val seededUsers = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    val seededConversations = mutableListOf<UUID>()

    fun worker(
        objectStore: ObjectStore,
        emailSender: EmailSender,
    ): DataExportWorker =
        DataExportWorker(
            dataSource = dataSource,
            requests = requestRepo,
            gather = gatherRepo,
            archiveService = archiveService,
            objectStore = objectStore,
            emailSender = emailSender,
            notificationEmitter = notificationEmitter,
        )

    fun exec(
        sql: String,
        vararg args: Any?,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, a ->
                    if (a == null) ps.setNull(i + 1, java.sql.Types.OTHER) else ps.setObject(i + 1, a)
                }
                ps.executeUpdate()
            }
        }
    }

    // Test-only triggers need the owner: the migrator, not the suite DB_USER (main_app in CI, #657).
    fun ownerExec(sql: String) = TestDb.migratorConnection().use { conn -> conn.createStatement().use { it.execute(sql) } }

    /** A bare user with an email (for the delivery-email path). */
    fun seedUser(
        emailAddr: String? = "export@example.com",
        shadowBanned: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, bio, email, date_of_birth, invite_code_prefix, is_shadow_banned)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "dxw_$short")
                ps.setString(3, "Worker Export Test")
                ps.setString(4, "my bio")
                if (emailAddr != null) ps.setString(5, emailAddr) else ps.setNull(5, java.sql.Types.VARCHAR)
                ps.setDate(6, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(7, "w${short.take(7)}")
                ps.setBoolean(8, shadowBanned)
                ps.executeUpdate()
            }
        }
        seededUsers += id
        return id
    }

    fun seedAdmin(): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "INSERT INTO admin_users (id, email, display_name, password_hash, role) VALUES (?, ?, ?, ?, 'moderator')",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "admin_$short@example.com")
                ps.setString(3, "Admin $short")
                ps.setString(4, "argon2-hash")
                ps.executeUpdate()
            }
        }
        seededAdmins += id
        return id
    }

    // Old requested_at: seeded rows sort ahead of any residual pending row in a shared DB, so the
    // oldest-first per-run cap (MAX_EXPORTS_PER_RUN) always reaches them.
    fun seedPendingRequest(
        userId: UUID,
        requestedAt: Instant = Instant.parse("2000-01-01T00:00:00Z"),
    ): UUID {
        val id = UUID.randomUUID()
        exec(
            "INSERT INTO data_export_requests (id, user_id, status, requested_at) VALUES (?, ?, 'pending', ?)",
            id,
            userId,
            Timestamp.from(requestedAt),
        )
        return id
    }

    /** Deep-ocean post (no kabupaten covers -10.5/105.0) so it can't pollute geo-timeline suites. */
    fun seedPost(
        authorId: UUID,
        content: String,
        deleted: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, city_name, display_location, actual_location, deleted_at)
                VALUES (?, ?, ?, 'Deep Ocean',
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ST_SetSRID(ST_MakePoint(105.0, -10.5), 4326)::geography,
                  ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, authorId)
                ps.setString(3, content)
                if (deleted) ps.setTimestamp(4, Timestamp.from(Instant.now())) else ps.setNull(4, java.sql.Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun seedConversationWith(
        owner: UUID,
        peer: UUID,
    ): UUID {
        val convId = UUID.randomUUID()
        exec("INSERT INTO conversations (id, created_by) VALUES (?, ?)", convId, owner)
        exec("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, 1)", convId, owner)
        exec("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, 2)", convId, peer)
        seededConversations += convId
        return convId
    }

    fun seedMessage(
        convId: UUID,
        senderId: UUID,
        content: String,
    ) {
        exec(
            "INSERT INTO chat_messages (id, conversation_id, sender_id, content) VALUES (?, ?, ?, ?)",
            UUID.randomUUID(),
            convId,
            senderId,
            content,
        )
    }

    fun cleanup() {
        dataSource.connection.use { conn ->
            seededConversations.forEach { cid ->
                conn.prepareStatement("DELETE FROM chat_messages WHERE conversation_id = ?").use {
                    it.setObject(1, cid)
                    it.executeUpdate()
                }
                conn.prepareStatement("DELETE FROM conversation_participants WHERE conversation_id = ?").use {
                    it.setObject(1, cid)
                    it.executeUpdate()
                }
                conn.prepareStatement("DELETE FROM conversations WHERE id = ?").use {
                    it.setObject(1, cid)
                    it.executeUpdate()
                }
            }
            seededUsers.forEach { id ->
                listOf(
                    "DELETE FROM data_export_requests WHERE user_id = ?",
                    "DELETE FROM notifications WHERE user_id = ?",
                    "DELETE FROM username_history WHERE user_id = ?",
                    "DELETE FROM post_likes WHERE user_id = ?",
                    "DELETE FROM post_replies WHERE author_id = ?",
                    "DELETE FROM reports WHERE reporter_id = ?",
                    "DELETE FROM subscription_events WHERE user_id = ?",
                    "DELETE FROM refresh_tokens WHERE user_id = ?",
                    "DELETE FROM login_events WHERE user_id = ?",
                ).forEach { sql ->
                    conn.prepareStatement(sql).use {
                        it.setObject(1, id)
                        it.executeUpdate()
                    }
                }
                conn.prepareStatement("DELETE FROM follows WHERE follower_id = ? OR followee_id = ?").use {
                    it.setObject(1, id)
                    it.setObject(2, id)
                    it.executeUpdate()
                }
                conn.prepareStatement("DELETE FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?").use {
                    it.setObject(1, id)
                    it.setObject(2, id)
                    it.executeUpdate()
                }
                conn.prepareStatement("DELETE FROM posts WHERE author_id = ?").use {
                    it.setObject(1, id)
                    it.executeUpdate()
                }
            }
            seededAdmins.forEach { id ->
                withAuditLogImmutabilityBypassed { owner ->
                    owner.prepareStatement("DELETE FROM admin_actions_log WHERE admin_id = ?").use {
                        it.setObject(1, id)
                        it.executeUpdate()
                    }
                }
            }
            seededUsers.forEach { id ->
                conn.prepareStatement("DELETE FROM users WHERE id = ?").use {
                    it.setObject(1, id)
                    it.executeUpdate()
                }
            }
            seededAdmins.forEach { id ->
                conn.prepareStatement("DELETE FROM admin_users WHERE id = ?").use {
                    it.setObject(1, id)
                    it.executeUpdate()
                }
            }
        }
        seededUsers.clear()
        seededAdmins.clear()
        seededConversations.clear()
    }

    afterTest { cleanup() }
    afterSpec { dataSource.close() }

    fun statusOf(requestId: UUID): String =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT status FROM data_export_requests WHERE id = ?").use { ps ->
                ps.setObject(1, requestId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString("status")
                }
            }
        }

    fun attemptCountOf(requestId: UUID): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT attempt_count FROM data_export_requests WHERE id = ?").use { ps ->
                ps.setObject(1, requestId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt("attempt_count")
                }
            }
        }

    fun notificationCount(userId: UUID): Int =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'data_export_ready'").use { ps ->
                ps.setObject(1, userId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    /** Unzips the captured archive into name → UTF-8-text. */
    fun unzip(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                out[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                entry = zis.nextEntry
            }
        }
        return out
    }

    /**
     * Captures the worker logger's events for the duration of [block] so a test can assert what
     * the worker did (or did NOT) log. Mirrors the idiom in
     * [id.nearyou.app.admin.PrivacyFlipWorkerRouteTest].
     */
    fun withLogCapture(
        loggerName: String = "id.nearyou.app.account.DataExportWorker",
        block: (ListAppender<ILoggingEvent>) -> Unit,
    ) {
        val logger = LoggerFactory.getLogger(loggerName) as LogbackLogger
        val appender = ListAppender<ILoggingEvent>()
        appender.start()
        logger.addAppender(appender)
        val previous = logger.level
        logger.level = Level.TRACE
        try {
            block(appender)
        } finally {
            logger.detachAppender(appender)
            logger.level = previous
            appender.stop()
        }
    }

    // ---- 8.5 / 8.9 happy path --------------------------------------------

    "8.5 happy path: pending → ready + key + ~24h deadline + notification + one email" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender(SendResult.Sent("msg-1"))
        val uid = seedUser(emailAddr = "person@example.com")
        val reqId = seedPendingRequest(uid)

        val result = runBlocking { worker(store, email).execute() }

        result.readyCount shouldBe 1
        statusOf(reqId) shouldBe "ready"

        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT r2_object_key, download_expires_at FROM data_export_requests WHERE id = ?").use { ps ->
                ps.setObject(1, reqId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString("r2_object_key") shouldBe "exports/$uid/$reqId.zip"
                    val deadline = rs.getTimestamp("download_expires_at").toInstant()
                    val expected = Instant.now().plus(24, ChronoUnit.HOURS)
                    (Duration.between(deadline, expected).abs().toMinutes() < 5) shouldBe true
                }
            }
        }
        // One upload + one email + exactly one notification.
        store.putCount.get() shouldBe 1
        email.sends.size shouldBe 1
        email.sends.single().to shouldBe "person@example.com"
        notificationCount(uid) shouldBe 1
    }

    "8.9 notification row has type=data_export_ready, body_data {signed_url, expires_at}, NULL target" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }

        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT type, target_type, target_id, body_data::text AS bd FROM notifications WHERE user_id = ?",
            ).use { ps ->
                ps.setObject(1, uid)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString("type") shouldBe "data_export_ready"
                    (rs.getString("target_type") == null) shouldBe true
                    (rs.getString("target_id") == null) shouldBe true
                    val body = Json.parseToJsonElement(rs.getString("bd")).jsonObject
                    (body["signed_url"]?.jsonPrimitive?.content == "https://fake.r2.example/exports/$uid/$reqId.zip?sig=test") shouldBe true
                    (body["expires_at"]?.jsonPrimitive?.content?.isNotBlank() == true) shouldBe true
                }
            }
        }
    }

    // ---- 8.6 concurrency --------------------------------------------------

    "8.6 two parallel invocations over one pending request → exactly one processes it" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        val (r1, r2) =
            runBlocking {
                val a = async { worker(store, email).execute() }
                val b = async { worker(store, email).execute() }
                awaitAll(a, b).let { it[0] to it[1] }
            }

        // Exactly one invocation reports ready; the row is processed once.
        (r1.readyCount + r2.readyCount) shouldBe 1
        statusOf(reqId) shouldBe "ready"
        store.putCount.get() shouldBe 1
        notificationCount(uid) shouldBe 1
        email.sends.size shouldBe 1
    }

    // ---- 8.7 fail-soft ----------------------------------------------------

    "8.7a ObjectStore throws → status=failed + attempt_count≥1, no ready/notification/email" {
        val store = CapturingObjectStore(throwOnPut = true)
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        val result = runBlocking { worker(store, email).execute() }

        result.failedCount shouldBe 1
        result.readyCount shouldBe 0
        statusOf(reqId) shouldBe "failed"
        (attemptCountOf(reqId) >= 1) shouldBe true
        notificationCount(uid) shouldBe 0
        email.sends.size shouldBe 0
    }

    "8.7a ObjectStore unconfigured (presign would throw too) → failed, nothing delivered" {
        val store = CapturingObjectStore(throwOnPut = true, configured = false)
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }

        statusOf(reqId) shouldBe "failed"
        (attemptCountOf(reqId) >= 1) shouldBe true
        notificationCount(uid) shouldBe 0
        email.sends.size shouldBe 0
    }

    "8.7a upload OK but presign throws → failed and the uploaded archive is deleted (#548)" {
        val store = CapturingObjectStore(throwOnPresign = true)
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        val result = runBlocking { worker(store, email).execute() }

        result.failedCount shouldBe 1
        statusOf(reqId) shouldBe "failed"
        store.putCount.get() shouldBe 1
        // A failed row never reaches the retention sweep, so the worker removes the archive itself.
        store.deletes shouldBe listOf("exports/$uid/$reqId.zip")
        notificationCount(uid) shouldBe 0
        email.sends.size shouldBe 0
    }

    "8.7a upload + presign OK but the ready update throws → failed and the uploaded archive is deleted (#548)" {
        val store = CapturingObjectStore()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)
        // Fail only this request's `ready` UPDATE (a function scoped to its id; dropped in finally).
        ownerExec(
            """
            CREATE OR REPLACE FUNCTION de_test_fail_ready() RETURNS trigger LANGUAGE plpgsql AS '
            BEGIN
              IF NEW.status = ''ready'' AND NEW.id = ''$reqId'' THEN
                RAISE EXCEPTION ''simulated ready update failure'';
              END IF;
              RETURN NEW;
            END'
            """.trimIndent(),
        )
        ownerExec(
            "CREATE TRIGGER de_test_fail_ready BEFORE UPDATE ON data_export_requests " +
                "FOR EACH ROW EXECUTE FUNCTION de_test_fail_ready()",
        )
        try {
            val result = runBlocking { worker(store, RecordingEmailSender()).execute() }

            result.failedCount shouldBe 1
            statusOf(reqId) shouldBe "failed"
            store.deletes shouldBe listOf("exports/$uid/$reqId.zip")
        } finally {
            ownerExec("DROP TRIGGER IF EXISTS de_test_fail_ready ON data_export_requests")
            ownerExec("DROP FUNCTION IF EXISTS de_test_fail_ready()")
        }
    }

    "8.7a the orphan delete is best effort: when it throws too, the row is failed and the WARN carries no key" {
        val store = CapturingObjectStore(throwOnPresign = true, throwOnDelete = true)
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        withLogCapture { appender ->
            val result = runBlocking { worker(store, RecordingEmailSender()).execute() }

            result.failedCount shouldBe 1
            statusOf(reqId) shouldBe "failed"
            store.deletes shouldBe listOf("exports/$uid/$reqId.zip")
            val warns =
                appender.list.filter { it.level == Level.WARN }
                    .map { it.formattedMessage }
                    .filter { it.contains("event=data_export_orphan_delete_failed") }
            warns.size shouldBe 1
            warns.single() shouldNotContain "exports/"
        }
    }

    "8.7a a failed put still deletes the key (an upload that errors may have landed)" {
        val store = CapturingObjectStore(throwOnPut = true)
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        runBlocking { worker(store, RecordingEmailSender()).execute() }

        statusOf(reqId) shouldBe "failed"
        store.deletes shouldBe listOf("exports/$uid/$reqId.zip")
    }

    "8.7b upload OK but EmailSender fails → stays READY (notification emitted), NOT reverted; failure log carries no PII" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender(SendResult.Failed("smtp_5xx"))
        // Distinctive recipient so we can prove it never appears in the failure log line.
        val recipient = "secret.recipient.8b7@example.com"
        val uid = seedUser(emailAddr = recipient)
        val reqId = seedPendingRequest(uid)

        withLogCapture { appender ->
            val result = runBlocking { worker(store, email).execute() }

            // The email failed, but the export is the in-app-notification-durable channel → READY.
            result.readyCount shouldBe 1
            statusOf(reqId) shouldBe "ready"
            notificationCount(uid) shouldBe 1
            email.sends.size shouldBe 1 // attempted, returned Failed; the worker does not revert

            // The failure path must have logged (proves we exercised the email branch)…
            val lines = appender.list.map { it.formattedMessage }
            lines.any { it.contains("event=data_export_email_failed") } shouldBe true
            // …but NO log line may leak PII: not the recipient address, and not the signed download
            // URL (the CapturingObjectStore presigns a fake.r2.example host — its presence in any
            // log line would mean the URL leaked).
            lines.none { it.contains(recipient) } shouldBe true
            lines.none { it.contains("fake.r2.example") } shouldBe true
            lines.none { it.contains("?sig=") } shouldBe true
        }
    }

    // ---- 8.8 scope matrix -------------------------------------------------

    "8.8 archive contains the canonical Included categories" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val files = unzip(store.puts.values.single())

        // Exactly the documented set: a missing entry AND an extra (undocumented) one both fail.
        files.keys shouldBe
            setOf(
                "profile.json", "username_history.csv", "posts.csv", "post_edits.csv", "likes.csv",
                "replies.csv", "follows.csv", "blocks.csv", "chat_messages.csv", "chat_read_state.csv",
                "reports.csv", "notifications.csv", "moderation_actions.csv", "session_history.csv",
                "subscription_history.csv", "manifest.json", "README.txt",
            )
    }

    "8.8 manifest.json lists every archive entry except itself (README.txt included)" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val files = unzip(store.puts.values.single())
        val listed =
            Json.parseToJsonElement(files.getValue("manifest.json")).jsonObject.getValue("files")
                .jsonArray
                .map { it.jsonPrimitive.content }

        listed.toSet() shouldBe files.keys - "manifest.json"
        listed.size shouldBe listed.toSet().size // no duplicates
    }

    "8.8 session history is sourced from login_events and now includes the IP + /24 subnet" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        dataSource.connection.use { conn ->
            // an in-window login event with an IP
            conn.prepareStatement(
                "INSERT INTO login_events (user_id, event_type, ip, device_fingerprint_hash) " +
                    "VALUES (?, 'signin', ?::inet, ?)",
            ).use { ps ->
                ps.setObject(1, uid)
                ps.setString(2, "203.0.113.45")
                ps.setString(3, "fp-export")
                ps.executeUpdate()
            }
            // a >90-day-old event — must be EXCLUDED by the export's 90-day window
            conn.prepareStatement(
                "INSERT INTO login_events (user_id, occurred_at, event_type, ip) " +
                    "VALUES (?, NOW() - INTERVAL '91 days', 'signin', ?::inet)",
            ).use { ps ->
                ps.setObject(1, uid)
                ps.setString(2, "198.51.100.7")
                ps.executeUpdate()
            }
        }
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val csv = unzip(store.puts.values.single())["session_history.csv"]!!

        csv.contains("occurred_at") shouldBe true // login_events-sourced header
        csv.contains("event_type") shouldBe true
        csv.contains("ip_subnet_24") shouldBe true
        csv.contains("203.0.113.45") shouldBe true // the IP is now present (omitted pre-V35)
        csv.contains("203.0.113.0/24") shouldBe true // the generated /24 subnet
        csv.contains("198.51.100.7") shouldBe false // the >90-day row is outside the window
    }

    "8.8 chat export carries sent AND received with the peer id HASHED (raw id/username absent)" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val owner = seedUser()
        val peer = seedUser(emailAddr = null)
        // Make the peer username distinctive so we can assert it never appears raw.
        val peerUsername =
            dataSource.connection.use { conn ->
                conn.prepareStatement("SELECT username FROM users WHERE id = ?").use { ps ->
                    ps.setObject(1, peer)
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getString(1)
                    }
                }
            }
        val conv = seedConversationWith(owner, peer)
        seedMessage(conv, owner, "hello from owner")
        seedMessage(conv, peer, "hi back from peer")
        seedPendingRequest(owner)

        runBlocking { worker(store, email).execute() }
        val chat = unzip(store.puts.values.single())["chat_messages.csv"]!!

        // Both directions present.
        chat.contains("hello from owner") shouldBe true
        chat.contains("hi back from peer") shouldBe true
        chat.contains("sent") shouldBe true
        chat.contains("received") shouldBe true
        // The peer's RAW id and username NEVER appear; the HMAC of the peer id DOES.
        chat.contains(peer.toString()) shouldBe false
        chat.contains(peerUsername) shouldBe false
        val expectedHash = PeerIdHasher.fromSecret(null).hash(owner, peer)
        chat.contains(expectedHash) shouldBe true
    }

    "8.8 posts export carries the user's own actual_location + city (not the fuzzed display)" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        seedPost(uid, "my located post")
        seedPost(uid, "soft deleted post", deleted = true)
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val posts = unzip(store.puts.values.single())["posts.csv"]!!

        posts.contains("my located post") shouldBe true
        posts.contains("soft deleted post") shouldBe true // soft-deleted-in-grace included
        // Own actual_location (the deep-ocean seed coords) + city are present.
        posts.contains("105.0") shouldBe true
        posts.contains("-10.5") shouldBe true
        posts.contains("Deep Ocean") shouldBe true
    }

    "8.8 out-of-scope categories are absent from the archive" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val names = unzip(store.puts.values.single()).keys

        // No reports-received, attestation, admin-audit, CSAM, or rejected_identifiers files.
        names.none { it.contains("reports_received", ignoreCase = true) } shouldBe true
        names.none { it.contains("attestation", ignoreCase = true) } shouldBe true
        names.none { it.contains("admin_audit", ignoreCase = true) || it.contains("audit_log", ignoreCase = true) } shouldBe true
        names.none { it.contains("csam", ignoreCase = true) } shouldBe true
        names.none { it.contains("rejected_identifier", ignoreCase = true) } shouldBe true
    }

    "8.8 shadow-ban stealth: a shadow-banned user's archive reveals no shadow-ban" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val admin = seedAdmin()
        val uid = seedUser(shadowBanned = true)
        // A shadow-ban moderation entry that MUST be filtered out of moderation_actions — the
        // real report-queue shape (keyed to the queue row, the author in after_state.user_id).
        exec(
            """
            INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id, after_state)
            VALUES (?, 'moderation_queue_resolved', 'moderation_queue', ?,
                    jsonb_build_object('resolution', 'shadow_ban_author', 'is_shadow_banned', TRUE, 'user_id', ?::text))
            """.trimIndent(),
            admin,
            UUID.randomUUID().toString(),
            uid.toString(),
        )
        // Direct shadow-ban + its lift (target_type='user') — neither may surface.
        listOf("user_shadow_banned", "user_shadow_unbanned").forEach { action ->
            exec(
                "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id) VALUES (?, ?, 'user', ?)",
                admin,
                action,
                uid.toString(),
            )
        }
        // A benign moderation entry that SHOULD appear.
        exec(
            "INSERT INTO admin_actions_log (admin_id, action_type, target_type, target_id) VALUES (?, 'user_warned', 'user', ?)",
            admin,
            uid.toString(),
        )
        seedPendingRequest(uid)

        runBlocking { worker(store, email).execute() }
        val files = unzip(store.puts.values.single())

        // No file anywhere reveals the shadow-ban.
        files.values.none { it.contains("shadow_ban", ignoreCase = true) } shouldBe true
        files.values.none { it.contains("is_shadow_banned", ignoreCase = true) } shouldBe true
        // "shadow_ban" doesn't match user_shadow_unbanned; check the moderation file for any shadow entry.
        files["moderation_actions.csv"]!!.contains("shadow", ignoreCase = true) shouldBe false
        // The benign moderation action still surfaces.
        files["moderation_actions.csv"]!!.contains("user_warned") shouldBe true
        // profile.json carries no shadow-ban field.
        files["profile.json"]!!.contains("shadow", ignoreCase = true) shouldBe false
    }

    "8.8 no other user's raw data leaks into the archive (peer-only hashing)" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val owner = seedUser()
        val other = seedUser(emailAddr = null)
        val blocked = seedUser(emailAddr = null)
        // owner and other follow each other; owner blocks a third account (a blocked pair has no
        // follow edge in the app, and the export leaves a leftover one out, #668).
        exec("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", owner, other)
        exec("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", other, owner)
        exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", owner, blocked)
        seedPendingRequest(owner)

        runBlocking { worker(store, email).execute() }
        val files = unzip(store.puts.values.single())

        // The peers' raw UUIDs appear in no file (follow + block peers are HMAC-hashed).
        files.values.none { it.contains(other.toString()) || it.contains(blocked.toString()) } shouldBe true
        // The HMACs of their ids are present in follows + blocks.
        files["follows.csv"]!!.contains(PeerIdHasher.fromSecret(null).hash(owner, other)) shouldBe true
        files["blocks.csv"]!!.contains(PeerIdHasher.fromSecret(null).hash(owner, blocked)) shouldBe true
    }

    // ---- 2.2 the reusable single-request seam (processSingle) --------------
    // The admin Data Export Queue trigger (admin-data-export-queue) consumes this
    // exact seam — addressable by a single request id, identical claim/fail-soft/
    // claim-race semantics as the batch run.

    "2.2 processSingle on a claimable pending request reaches ready (key + notification)" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender(SendResult.Sent("msg-seam"))
        val uid = seedUser(emailAddr = "seam@example.com")
        val reqId = seedPendingRequest(uid)

        val outcome = runBlocking { worker(store, email).processSingle(reqId) }

        outcome shouldBe DataExportProcessOutcome.READY
        statusOf(reqId) shouldBe "ready"
        store.putCount.get() shouldBe 1
        notificationCount(uid) shouldBe 1
        email.sends.size shouldBe 1
    }

    "2.2 processSingle on a non-claimable (processing) request is a SKIPPED no-op" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)
        exec("UPDATE data_export_requests SET status = 'processing', started_at = NOW() WHERE id = ?", reqId)

        val outcome = runBlocking { worker(store, email).processSingle(reqId) }

        outcome shouldBe DataExportProcessOutcome.SKIPPED
        statusOf(reqId) shouldBe "processing" // untouched
        store.putCount.get() shouldBe 0
        notificationCount(uid) shouldBe 0
        email.sends.size shouldBe 0
    }

    "2.2 processSingle on a non-claimable (ready) request is a SKIPPED no-op" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)
        exec(
            "UPDATE data_export_requests SET status = 'ready', r2_object_key = 'exports/x.zip', " +
                "completed_at = NOW(), download_expires_at = NOW() + INTERVAL '24 hours' WHERE id = ?",
            reqId,
        )

        val outcome = runBlocking { worker(store, email).processSingle(reqId) }

        outcome shouldBe DataExportProcessOutcome.SKIPPED
        statusOf(reqId) shouldBe "ready" // untouched
        store.putCount.get() shouldBe 0
        notificationCount(uid) shouldBe 0
    }

    "2.2 execute() processes its pending snapshot through the seam, below the cap (two requests → both ready)" {
        // Proves the batch run processes its pending set via the same single-request seam
        // (account-data-export spec "The batch worker uses the same seam") — two distinct
        // users' pending requests both reach ready in one execute() pass.
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val u1 = seedUser()
        val u2 = seedUser()
        val r1 = seedPendingRequest(u1)
        val r2 = seedPendingRequest(u2)

        val result = runBlocking { worker(store, email).execute() }

        result.readyCount shouldBe 2
        result.processedCount shouldBe 2
        result.remainingCount shouldBe 0
        statusOf(r1) shouldBe "ready"
        statusOf(r2) shouldBe "ready"
        notificationCount(u1) shouldBe 1
        notificationCount(u2) shouldBe 1
    }

    "execute() processes at most MAX_EXPORTS_PER_RUN (oldest first); the remainder stays pending for the next run" {
        val store = CapturingObjectStore()
        val email = RecordingEmailSender()
        val cap = DataExportWorker.MAX_EXPORTS_PER_RUN
        val base = Instant.parse("1999-01-01T00:00:00Z")
        // Inserted NEWEST first, so heap/insertion order is the reverse of requested_at order:
        // only the snapshot's `ORDER BY requested_at ASC` makes the oldest `cap` rows win.
        val requests =
            (cap downTo 0)
                .map { i -> seedPendingRequest(seedUser(), base.plusSeconds(i.toLong())) }
                .reversed() // index 0 = oldest

        val first = runBlocking { worker(store, email).execute() }

        first.processedCount shouldBe cap
        first.remainingCount shouldBe 1 // the cap is reported, not a silent truncation
        requests.take(cap).forEach { statusOf(it) shouldBe "ready" }
        statusOf(requests.last()) shouldBe "pending"

        // The next scheduled run picks up the remainder.
        val second = runBlocking { worker(store, email).execute() }
        second.remainingCount shouldBe 0
        statusOf(requests.last()) shouldBe "ready"
    }

    "route: POST /internal/data-export-worker reports the cap remainder as `remaining` in the 200 body and the applied log" {
        // The wire half of the per-run cap: DataExportWorkerRoute maps remainingCount to the
        // `remaining` JSON field and the event=data_export_worker_applied log line.
        val cap = DataExportWorker.MAX_EXPORTS_PER_RUN
        val base = Instant.parse("1999-01-01T00:00:00Z")
        (0..cap).forEach { i -> seedPendingRequest(seedUser(), base.plusSeconds(i.toLong())) }
        val (pubKey, privKey) = rsaKeypair()
        val verifier =
            GoogleOidcTokenVerifier(
                audience = TEST_AUDIENCE,
                allowedPrincipals = setOf(TEST_OIDC_PRINCIPAL),
                jwkProvider = StaticJwkProvider(mapOf(TEST_KID to FakeJwk(TEST_KID, pubKey))),
            )
        val routeWorker = worker(CapturingObjectStore(), RecordingEmailSender())

        withLogCapture("id.nearyou.app.account.DataExportWorkerRoute") { appender ->
            testApplication {
                application {
                    install(ContentNegotiation) { json() }
                    routing { route("/internal") { dataExportWorkerRoute(routeWorker, verifier) } }
                }
                val resp =
                    client.post("/internal/data-export-worker") {
                        header(HttpHeaders.Authorization, "Bearer ${signedJwt(privKey, pubKey)}")
                    }
                resp.status shouldBe HttpStatusCode.OK
                val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                body["processed"]?.jsonPrimitive?.int shouldBe cap
                body["remaining"]?.jsonPrimitive?.int shouldBe 1
            }
            appender.list
                .map { it.formattedMessage }
                .single { it.contains("event=data_export_worker_applied") } shouldContain "remaining=1"
        }
    }

    "2.2 processSingle fail-soft: gather/upload failure → failed + attempt_count++, no ready/notification" {
        val store = CapturingObjectStore(throwOnPut = true)
        val email = RecordingEmailSender()
        val uid = seedUser()
        val reqId = seedPendingRequest(uid)

        val outcome = runBlocking { worker(store, email).processSingle(reqId) }

        outcome shouldBe DataExportProcessOutcome.FAILED
        statusOf(reqId) shouldBe "failed"
        (attemptCountOf(reqId) >= 1) shouldBe true
        notificationCount(uid) shouldBe 0
        email.sends.size shouldBe 0
    }
})
