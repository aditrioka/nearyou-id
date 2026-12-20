package id.nearyou.app.account

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import id.nearyou.app.TestDb
import id.nearyou.app.infra.r2.NoOpObjectStore
import id.nearyou.app.infra.r2.ObjectStore
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.io.File
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import ch.qos.logback.classic.Logger as LogbackLogger

private class CapturingStore(
    private val configured: Boolean = true,
    private val onPut: suspend () -> Unit = {},
) : ObjectStore {
    val objects = mutableMapOf<String, String>()

    override fun isConfigured() = configured

    override suspend fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        onPut()
        objects[key] = bytes.decodeToString()
    }

    override suspend fun presignedGetUrl(
        key: String,
        ttl: Duration,
    ) = error("unused")

    override suspend fun delete(key: String) = error("the deletion log is write-once")
}

private fun Connection.run(
    sql: String,
    vararg args: Any?,
): Int =
    prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

private fun <T> Connection.one(
    sql: String,
    vararg args: Any,
    read: (java.sql.ResultSet) -> T,
): T =
    prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeQuery().use { rs ->
            rs.next()
            read(rs)
        }
    }

/** The other side of the follows, blocks and the conversation below. */
private fun Connection.seedPeer(): UUID {
    val id = UUID.randomUUID()
    val short = id.toString().take(8)
    run(
        "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix) VALUES (?, ?, 'Peer', DATE '1990-01-01', ?)",
        id,
        "dlp_$short",
        short,
    )
    return id
}

/** A live user with a row in every table the hard delete empties, and in the main ones it keeps. */
private fun Connection.seedPerson(peer: UUID): UUID {
    val id = UUID.randomUUID()
    val short = id.toString().take(8)
    run(
        """
        INSERT INTO users (id, username, display_name, bio, email, google_id_hash, apple_id_hash, device_fingerprint_hash,
                           date_of_birth, apple_relay_email, invite_code_prefix, analytics_consent)
        VALUES (?, ?, 'Nama Asli', 'bio', ?, ?, ?, ?, DATE '1990-01-01', TRUE, ?, '{"analytics": true}'::jsonb)
        """,
        id,
        "dl_$short",
        "$short@example.com",
        "g_$short",
        "a_$short",
        "d_$short",
        short,
    )
    val post = UUID.randomUUID()
    run(
        """
        INSERT INTO posts (id, author_id, content, display_location, actual_location)
        SELECT ?, ?, 'halo', p, p FROM (SELECT ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326)::geography AS p) loc
        """,
        post,
        id,
    )
    run("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)", post, id)
    run("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?), (?, ?)", id, peer, peer, id)
    run("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?), (?, ?)", id, peer, peer, id)
    run("INSERT INTO user_fcm_tokens (user_id, platform, token) VALUES (?, 'android', ?)", id, "fcm_$short")
    run("INSERT INTO notifications (user_id, type) VALUES (?, 'followed')", id)
    run("INSERT INTO login_events (user_id, event_type, ip) VALUES (?, 'signin', '203.0.113.7')", id)
    run(
        "INSERT INTO refresh_tokens (id, family_id, user_id, token_hash, expires_at) VALUES (?, ?, ?, ?, NOW() + INTERVAL '1 day')",
        UUID.randomUUID(),
        UUID.randomUUID(),
        id,
        "rt_$short",
    )
    val conversation = UUID.randomUUID()
    run("INSERT INTO conversations (id, created_by) VALUES (?, ?)", conversation, peer)
    run(
        """
        INSERT INTO chat_messages (conversation_id, sender_id, embedded_post_id, embedded_post_author_id, embedded_post_snapshot)
        VALUES (?, ?, ?, ?, '{"content": "halo", "authorUsername": "asli", "authorDisplayName": "Nama Asli"}'::jsonb)
        """,
        conversation,
        id,
        post,
        id,
    )
    return id
}

private fun Connection.seedDueRequest(userId: UUID): UUID {
    val id = UUID.randomUUID()
    run(
        "INSERT INTO deletion_requests (id, user_id, scheduled_hard_delete_at, source) VALUES (?, ?, NOW() - INTERVAL '1 minute', 'user')",
        id,
        userId,
    )
    return id
}

@Tags("database")
class DeletionLogPublishTest : StringSpec({
    // Seeds and cleans up as the migrator; the worker runs as the runtime role.
    val dataSource = TestDb.migratorPool()
    val runtime = autoClose(TestDb.runtimePool())
    val seeded = mutableListOf<UUID>()

    fun seed(): UUID =
        dataSource.connection.use { conn ->
            val peer = conn.seedPeer()
            seeded += peer
            conn.seedPerson(peer).also { seeded += it }
        }

    fun request(userId: UUID): UUID = dataSource.connection.use { it.seedDueRequest(userId) }

    fun entries(
        store: CapturingStore,
        userId: UUID,
    ): List<JsonObject> =
        store.objects.values
            .flatMap { it.trim().lines() }
            .map { Json.parseToJsonElement(it).jsonObject }
            .filter { it.getValue("user_id").jsonPrimitive.content == userId.toString() }

    fun isTombstoned(userId: UUID): Boolean =
        dataSource.connection.use { conn ->
            conn.one("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", userId) { it.getBoolean(1) }
        }

    afterSpec {
        dataSource.use { pool ->
            pool.connection.use { conn ->
                val ids = conn.createArrayOf("uuid", seeded.toTypedArray())
                conn.run("DELETE FROM conversations WHERE created_by = ANY(?)", ids)
                conn.run("DELETE FROM deletion_log WHERE user_id = ANY(?)", ids)
                conn.run("DELETE FROM posts WHERE author_id = ANY(?)", ids)
                conn.run("DELETE FROM refresh_tokens WHERE user_id = ANY(?)", ids)
                conn.run("DELETE FROM users WHERE id = ANY(?)", ids)
            }
        }
    }

    "a hard delete is copied to a new dated object, with the database row's own values" {
        val store = CapturingStore()
        val user = seed()
        request(user)

        runBlocking { AccountHardDeleteWorker(runtime, deletionLogStore = store).execute() }

        store.objects.keys.single() shouldMatch Regex("^deletion-log/\\d{4}/\\d{2}/\\d{2}/\\d{8}T\\d{6}Z-[0-9a-f-]{36}\\.jsonl$")
        val entry = entries(store, user).single()
        entry.keys shouldBe setOf("id", "user_id", "executed_at", "source", "private")
        entry.getValue("private").jsonPrimitive.content shouldBe "false"
        dataSource.connection.use { conn ->
            conn.one("SELECT id, executed_at, source FROM deletion_log WHERE user_id = ?", user) {
                entry.getValue("id").jsonPrimitive.content shouldBe it.getString(1)
                Instant.parse(entry.getValue("executed_at").jsonPrimitive.content) shouldBe it.getTimestamp(2).toInstant()
                entry.getValue("source").jsonPrimitive.content shouldBe it.getString(3)
            }
        }
    }

    "the copy says that the account was private, also after its Premium ended" {
        val store = CapturingStore()
        val user = seed()
        dataSource.connection.use {
            it.run("UPDATE users SET private_profile_opt_in = TRUE, subscription_status = 'premium_active' WHERE id = ?", user)
        }
        request(user)
        val worker = AccountHardDeleteWorker(runtime, deletionLogStore = store)
        runBlocking { worker.execute() }
        dataSource.connection.use { it.run("UPDATE users SET subscription_status = 'free' WHERE id = ?", user) }
        runBlocking { worker.execute() }

        entries(store, user).map { it.getValue("private").jsonPrimitive.content } shouldBe listOf("true", "true")
    }

    "a failed copy does not fail the run, and the next run makes up for it under another key" {
        var down = true
        val store = CapturingStore { check(!down) { "R2 is down" } }
        val worker = AccountHardDeleteWorker(runtime, deletionLogStore = store)
        val user = seed()
        request(user)

        val logger = LoggerFactory.getLogger(AccountHardDeleteWorker::class.java) as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            runBlocking { worker.execute() }.deletedCount shouldBeGreaterThanOrEqual 1
        } finally {
            logger.detachAppender(appender)
        }
        isTombstoned(user) shouldBe true
        store.objects.keys.shouldBeEmpty()
        val warning = appender.list.single { "deletion_log_publish" in it.formattedMessage }
        warning.formattedMessage shouldMatch
            Regex("event=deletion_log_publish status=failed entries=\\d+ error_class=IllegalStateException")
        warning.throwableProxy shouldBe null

        down = false
        runBlocking { worker.execute() } // nothing is due any more
        entries(store, user) shouldHaveSize 1
        runBlocking { worker.execute() }
        store.objects.keys shouldHaveSize 2 // never overwritten: the bucket lock forbids it
    }

    "a store that hangs is given up on after the timeout" {
        var attempts = 0
        val store =
            CapturingStore {
                attempts++
                awaitCancellation()
            }
        val user = seed()
        request(user)

        runBlocking { AccountHardDeleteWorker(runtime, deletionLogStore = store, publishTimeout = 50.milliseconds).execute() }

        attempts shouldBe 1
        isTombstoned(user) shouldBe true
        store.objects.keys.shouldBeEmpty()
    }

    "an unconfigured store is never written to, and the deletion still happens" {
        val store = CapturingStore(configured = false)
        val user = seed()
        request(user)

        runBlocking { AccountHardDeleteWorker(runtime, deletionLogStore = store).execute() }

        isTombstoned(user) shouldBe true
        store.objects.keys.shouldBeEmpty()
    }

    "the immediate path (Apple S2S) copies the log too, and a no-op call does not" {
        val store = CapturingStore()
        val worker = AccountHardDeleteWorker(runtime, deletionLogStore = store)
        val user = seed()
        val requestId = request(user)

        runBlocking { worker.executeImmediate(requestId) } shouldBe true
        entries(store, user) shouldHaveSize 1
        runBlocking { worker.executeImmediate(requestId) } shouldBe false
        store.objects.keys shouldHaveSize 1
    }

    "entries older than 30 days are not repeated" {
        val store = CapturingStore()
        val old = UUID.randomUUID()
        val recent = UUID.randomUUID()
        seeded += listOf(old, recent)
        dataSource.connection.use { conn ->
            conn.run("INSERT INTO deletion_log (user_id, source, executed_at) VALUES (?, 'user', NOW() - INTERVAL '31 days')", old)
            conn.run("INSERT INTO deletion_log (user_id, source, executed_at) VALUES (?, 'user', NOW() - INTERVAL '29 days')", recent)
        }

        runBlocking { AccountHardDeleteWorker(runtime, deletionLogStore = store).execute() }

        entries(store, recent) shouldHaveSize 1
        entries(store, old).shouldBeEmpty()
    }
})

/**
 * `dev/backup/reconcile.sql` replays on a restored database what the worker did on the lost one, so
 * the two must leave the same state. One person goes through each; the state is compared after.
 */
@Tags("database")
class BackupReconcileParityTest : StringSpec({
    val workerSource = File("src/main/kotlin/id/nearyou/app/account/AccountHardDeleteWorker.kt").readText()
    val reconcileSql = File("../../dev/backup/reconcile.sql").readText()

    fun deletedTables(sql: String) = Regex("DELETE FROM (\\w+)").findAll(sql).map { it.groupValues[1] }.toSortedSet()

    fun tombstoneColumns(sql: String) =
        Regex("UPDATE users (?:u )?SET(.*?)(?:FROM|WHERE)", RegexOption.DOT_MATCHES_ALL)
            .find(sql)!!
            .groupValues[1]
            .let { Regex("(?m)^\\s*(\\w+)\\s*=").findAll(it) }
            .map { it.groupValues[1] }
            .toSortedSet()

    "reconcile.sql names the same cascade tables and tombstone columns as the worker" {
        deletedTables(workerSource).size shouldBe 6
        deletedTables(reconcileSql) shouldBe deletedTables(workerSource)
        tombstoneColumns(workerSource).size shouldBe 13
        tombstoneColumns(reconcileSql) shouldBe tombstoneColumns(workerSource)
    }

    "reconcile.sql takes the private state from the log, not from the restored row" {
        TestDb.migratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.run("CREATE TEMP TABLE restored_deletion_log (id uuid, user_id uuid, executed_at timestamptz, source text, private boolean)")
                // (opt-in in the backup, private in the log) to the recorded outcome.
                val people =
                    mapOf(
                        (false to true) to true, // turned private after the backup
                        (true to false) to false, // turned public after the backup, or the Premium ended
                        (false to null) to true, // an entry without the value
                    ).map { (state, private) ->
                        val (inBackup, inLog) = state
                        val id = conn.seedPeer()
                        conn.run(
                            "UPDATE users SET private_profile_opt_in = ?, subscription_status = 'premium_active', " +
                                "privacy_flip_scheduled_at = NOW() + INTERVAL '1 day' WHERE id = ?",
                            inBackup,
                            id,
                        )
                        conn.run(
                            "INSERT INTO restored_deletion_log VALUES (gen_random_uuid(), ?, NOW() - INTERVAL '2 days', 'user', ?::boolean)",
                            id,
                            inLog,
                        )
                        Triple(id, state, private)
                    }
                conn.createStatement().use { it.execute(reconcileSql) }
                people.forEach { (id, state, private) ->
                    withClue("(in the backup, in the log) = $state") {
                        conn.one("SELECT private_profile_opt_in, privacy_flip_scheduled_at FROM users WHERE id = ?", id) {
                            it.getBoolean(1) to it.getTimestamp(2)
                        } shouldBe (private to null)
                    }
                }
            } finally {
                conn.rollback()
            }
        }
    }

    "reconcile.sql moves the privacy window of a deletion that starts again" {
        TestDb.migratorConnection().use { conn ->
            conn.autoCommit = false
            try {
                conn.run("CREATE TEMP TABLE restored_deletion_log (id uuid, user_id uuid, executed_at timestamptz, source text, private boolean)")

                // (window in the backup, a pending request or not) to whether the window moves.
                val people =
                    listOf(
                        Triple("NOW() + INTERVAL '40 days'", true, true), // extended to the old deletion date
                        Triple("NOW() - INTERVAL '1 hour'", true, true), // looks over
                        Triple("NULL", true, false),
                        Triple("NOW() + INTERVAL '1 day'", false, false),
                    ).map { (window, pending, moves) ->
                        val id = conn.seedPeer()
                        conn.run("UPDATE users SET private_profile_opt_in = TRUE, privacy_flip_scheduled_at = $window WHERE id = ?", id)
                        if (pending) {
                            conn.run(
                                "INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source) VALUES (?, NOW() + INTERVAL '10 days', 'user')",
                                id,
                            )
                        }
                        Triple(id, window, moves)
                    }

                fun window(id: UUID) =
                    conn.one("SELECT privacy_flip_scheduled_at FROM users WHERE id = ?", id) { it.getTimestamp(1)?.toInstant() }
                val before = people.associate { (id) -> id to window(id) }
                conn.createStatement().use { it.execute(reconcileSql) }
                people.forEach { (id, inBackup, moves) ->
                    withClue("window in the backup: $inBackup") {
                        if (moves) {
                            conn.one(
                                "SELECT u.privacy_flip_scheduled_at = d.scheduled_hard_delete_at + INTERVAL '30 days' " +
                                    "AND d.scheduled_hard_delete_at = NOW() + INTERVAL '30 days' " +
                                    "FROM users u JOIN deletion_requests d ON d.user_id = u.id WHERE u.id = ?",
                                id,
                            ) { it.getBoolean(1) } shouldBe true
                        } else {
                            window(id) shouldBe before[id]
                        }
                    }
                }
            } finally {
                conn.rollback()
            }
        }
    }

    "reconcile.sql leaves the same state as the worker" {
        val runtime = autoClose(TestDb.runtimePool())
        TestDb.migratorConnection().use { conn ->
            val peers = List(2) { conn.seedPeer() }
            val viaWorker = conn.seedPerson(peers[0])
            val viaReconcile = conn.seedPerson(peers[1])
            val people = conn.createArrayOf("uuid", (peers + viaWorker + viaReconcile).toTypedArray())
            try {
                // Every column in the schema that points at a user: what is emptied and what is kept.
                val userColumns =
                    conn.prepareStatement(
                        """
                        SELECT c.conrelid::regclass::text, a.attname
                          FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
                         WHERE c.contype = 'f' AND c.confrelid = 'users'::regclass
                         ORDER BY 1, 2
                        """,
                    ).use { ps ->
                        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1) to rs.getString(2)) } }
                    }

                fun rowCounts(id: UUID): Map<String, Int> =
                    userColumns.associate { (table, column) ->
                        "$table.$column" to conn.one("SELECT count(*) FROM $table WHERE $column = ?", id) { it.getInt(1) }
                    }

                // Everything on the row except what is derived from the id or the clock.
                fun userRow(id: UUID): String =
                    conn.one(
                        """
                        SELECT (to_jsonb(u) - '{id,username,invite_code_prefix,created_at,updated_at,deleted_at}'::text[])::text
                               || (username = 'deleted_user_' || left(id::text, 8))::text
                               || (invite_code_prefix ~ '^0[0-9a-f]{7}${'$'}')::text
                               || (deleted_at IS NOT NULL)::text
                          FROM users u WHERE id = ?
                        """,
                        id,
                    ) { it.getString(1) }

                fun snapshot(id: UUID): String =
                    conn.one(
                        """
                        SELECT (embedded_post_snapshot - 'authorUsername')::text
                               || (embedded_post_snapshot ->> 'authorUsername' = u.username)::text
                          FROM chat_messages m JOIN users u ON u.id = m.embedded_post_author_id
                         WHERE m.embedded_post_author_id = ?
                        """,
                        id,
                    ) { it.getString(1) }

                conn.run("UPDATE users SET private_profile_opt_in = TRUE, subscription_status = 'premium_active' WHERE id = ANY(?)", people)
                val before = rowCounts(viaWorker)
                before.values.count { it > 0 } shouldNotBe 0
                val worker = AccountHardDeleteWorker(runtime, deletionLogStore = NoOpObjectStore)
                val requestId = conn.seedDueRequest(viaWorker)
                runBlocking { worker.executeImmediate(requestId) } shouldBe true
                conn.seedDueRequest(viaReconcile)

                // Rolled back afterwards: reconcile.sql writes an audit row, and those cannot be deleted.
                conn.autoCommit = false
                conn.run("CREATE TEMP TABLE restored_deletion_log (id uuid, user_id uuid, executed_at timestamptz, source text, private boolean)")
                conn.run("INSERT INTO restored_deletion_log VALUES (gen_random_uuid(), ?, NOW() - INTERVAL '2 days', 'user', TRUE)", viaReconcile)
                conn.createStatement().use { it.execute(reconcileSql) }

                rowCounts(viaReconcile) shouldBe rowCounts(viaWorker)
                rowCounts(viaReconcile) shouldNotBe before
                userRow(viaReconcile) shouldBe userRow(viaWorker)
                snapshot(viaReconcile) shouldBe snapshot(viaWorker)
                conn.one("SELECT count(*) FROM deletion_log WHERE user_id = ANY(?)", people) { it.getInt(1) } shouldBe 2
                conn.one("SELECT count(*) FROM deletion_requests WHERE user_id = ANY(?) AND executed_at IS NULL", people) {
                    it.getInt(1)
                } shouldBe 0
            } finally {
                // Still in autocommit when a check before the replay failed; rollback() would throw and hide it.
                if (!conn.autoCommit) conn.rollback()
                conn.autoCommit = true
                conn.run("DELETE FROM conversations WHERE created_by = ANY(?)", people)
                conn.run("DELETE FROM deletion_log WHERE user_id = ANY(?)", people)
                conn.run("DELETE FROM posts WHERE author_id = ANY(?)", people)
                conn.run("DELETE FROM refresh_tokens WHERE user_id = ANY(?)", people)
                conn.run("DELETE FROM users WHERE id = ANY(?)", people)
            }
        }
    }
})
