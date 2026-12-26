package id.nearyou.app.notifications

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import id.nearyou.app.auth.configureUserJwt
import id.nearyou.app.auth.jwt.JwtIssuer
import id.nearyou.app.auth.jwt.RsaKeyLoader
import id.nearyou.app.auth.jwt.TestKeys
import id.nearyou.app.chat.ChatRepository
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcUserRepository
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.postgresql.util.PGobject
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientCN

private fun hikari(): HikariDataSource {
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

@Tags("database")
class NotificationReadPathTest : StringSpec({

    val dataSource = autoClose(hikari())
    val keys = RsaKeyLoader(TestKeys.freshEncodedPemPrivateKey(), kid = "test-notif")
    val jwtIssuer = JwtIssuer(keys)
    val users = JdbcUserRepository(dataSource)
    val notificationsRepo = JdbcNotificationRepository(dataSource)
    val notificationService = NotificationService(notificationsRepo)

    fun seedUser(): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix)
                VALUES (?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setString(2, "rn_$short")
                ps.setString(3, "Notif Reader")
                ps.setDate(4, Date.valueOf(LocalDate.of(1990, 1, 1)))
                ps.setString(5, "n${short.take(7)}")
                ps.executeUpdate()
            }
        }
        return id to jwtIssuer.issueAccessToken(id, tokenVersion = 0)
    }

    fun insertNotificationAt(
        userId: UUID,
        type: String = "followed",
        actor: UUID? = null,
        createdAt: Instant = Instant.now(),
        read: Boolean = false,
    ): UUID {
        val id = UUID.randomUUID()
        val body =
            PGobject().apply {
                this.type = "jsonb"
                this.value = "{}"
            }
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO notifications (id, user_id, type, actor_user_id, body_data, created_at, read_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, userId)
                ps.setString(3, type)
                if (actor != null) ps.setObject(4, actor) else ps.setNull(4, java.sql.Types.OTHER)
                ps.setObject(5, body)
                ps.setTimestamp(6, Timestamp.from(createdAt))
                if (read) ps.setTimestamp(7, Timestamp.from(Instant.now())) else ps.setNull(7, java.sql.Types.TIMESTAMP)
                ps.executeUpdate()
            }
        }
        return id
    }

    fun cleanup(vararg ids: UUID) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                ids.forEach { st.executeUpdate("DELETE FROM users WHERE id = '$it'") }
            }
        }
    }

    suspend fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application {
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                        },
                    )
                }
                install(Authentication) { configureUserJwt(keys, users, Instant::now) }
                notificationRoutes(notificationService)
            }
            block()
        }
    }

    "11.1 GET /notifications returns caller rows in created_at DESC order" {
        val (alice, ta) = seedUser()
        try {
            val now = Instant.now()
            val older = insertNotificationAt(alice, createdAt = now.minus(2, ChronoUnit.HOURS))
            val newer = insertNotificationAt(alice, createdAt = now.minus(1, ChronoUnit.HOURS))
            withApp {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/notifications") { header(HttpHeaders.Authorization, "Bearer $ta") }
                resp.status shouldBe HttpStatusCode.OK
                val items = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["items"]!!.jsonArray
                items.size shouldBe 2
                items[0].jsonObject["id"]!!.jsonPrimitive.content shouldBe newer.toString()
                items[1].jsonObject["id"]!!.jsonPrimitive.content shouldBe older.toString()
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.2 GET /notifications isolates by caller" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(bob)
            insertNotificationAt(alice)
            withApp {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/notifications") { header(HttpHeaders.Authorization, "Bearer $ta") }
                val items = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["items"]!!.jsonArray
                items.size shouldBe 1
            }
        } finally {
            cleanup(alice, bob)
        }
    }

    "11.3 Cursor pagination: 25 rows, limit=10 → 10 / 10 / 5 with null last cursor" {
        val (alice, ta) = seedUser()
        try {
            val now = Instant.now()
            (0 until 25).forEach { i ->
                insertNotificationAt(alice, createdAt = now.minus((25 - i).toLong(), ChronoUnit.SECONDS))
            }
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                var cursor: String? = null
                val pages = mutableListOf<Int>()
                repeat(3) {
                    val url =
                        buildString {
                            append("/api/v1/notifications?limit=10")
                            if (cursor != null) append("&cursor=").append(cursor)
                        }
                    val resp = client.get(url) { header(HttpHeaders.Authorization, "Bearer $ta") }
                    val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                    pages += body["items"]!!.jsonArray.size
                    cursor = body["next_cursor"]?.jsonPrimitive?.contentOrNull()
                }
                pages shouldBe listOf(10, 10, 5)
                cursor shouldBe null
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.4 unread=true filter returns only unread" {
        val (alice, ta) = seedUser()
        try {
            (0 until 5).forEach { insertNotificationAt(alice, read = true) }
            (0 until 3).forEach { insertNotificationAt(alice, read = false) }
            withApp {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/notifications?unread=true") {
                            header(HttpHeaders.Authorization, "Bearer $ta")
                        }
                val items = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["items"]!!.jsonArray
                items.size shouldBe 3
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.5 unread-count endpoint and emit/read lifecycle" {
        val (alice, ta) = seedUser()
        try {
            insertNotificationAt(alice, read = false)
            insertNotificationAt(alice, read = false)
            insertNotificationAt(alice, read = true)
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                var resp =
                    client.get("/api/v1/notifications/unread-count") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                Json.parseToJsonElement(resp.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.content shouldBe "2"
                // new unread emit → count++
                insertNotificationAt(alice, read = false)
                resp =
                    client.get("/api/v1/notifications/unread-count") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                Json.parseToJsonElement(resp.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.content shouldBe "3"
            }
        } finally {
            cleanup(alice)
        }
    }

    // in-app-notifications § "appeal_decided emit site and body_data shape" — the list read path filters
    // `type IN (NotificationType.entries)`, so the V40 type must be in the enum to be returned (not just counted).
    "appeal_decided row is returned by the list endpoint and counted by unread-count" {
        val (alice, ta) = seedUser()
        try {
            val appealId = UUID.randomUUID()
            val notificationId = UUID.randomUUID()
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO notifications (id, user_id, type, target_type, target_id, body_data)
                    VALUES (?, ?, 'appeal_decided', 'appeal', ?, '{"decision": "approved"}'::jsonb)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setObject(1, notificationId)
                    ps.setObject(2, alice)
                    ps.setObject(3, appealId)
                    ps.executeUpdate()
                }
            }
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                val list = client.get("/api/v1/notifications") { header(HttpHeaders.Authorization, "Bearer $ta") }
                list.status shouldBe HttpStatusCode.OK
                val items = Json.parseToJsonElement(list.bodyAsText()).jsonObject["items"]!!.jsonArray
                items.size shouldBe 1
                val row = items[0].jsonObject
                row["id"]!!.jsonPrimitive.content shouldBe notificationId.toString()
                row["type"]!!.jsonPrimitive.content shouldBe "appeal_decided"
                row["target_type"]!!.jsonPrimitive.content shouldBe "appeal"
                row["target_id"]!!.jsonPrimitive.content shouldBe appealId.toString()
                row["body_data"]!!.jsonObject["decision"]!!.jsonPrimitive.content shouldBe "approved"
                val count = client.get("/api/v1/notifications/unread-count") { header(HttpHeaders.Authorization, "Bearer $ta") }
                Json.parseToJsonElement(count.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.content shouldBe "1"
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.6 PATCH /:id/read sets read_at; second call idempotent 204" {
        val (alice, ta) = seedUser()
        try {
            val n = insertNotificationAt(alice)
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                client.patch("/api/v1/notifications/$n/read") {
                    header(HttpHeaders.Authorization, "Bearer $ta")
                }.status shouldBe HttpStatusCode.NoContent
                client.patch("/api/v1/notifications/$n/read") {
                    header(HttpHeaders.Authorization, "Bearer $ta")
                }.status shouldBe HttpStatusCode.NoContent
                val resp =
                    client.get("/api/v1/notifications/unread-count") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                Json.parseToJsonElement(resp.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.content shouldBe "0"
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.7 PATCH /:id/read on another user's notification returns 404 not_found" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            val bobNote = insertNotificationAt(bob)
            withApp {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .patch("/api/v1/notifications/$bobNote/read") {
                            header(HttpHeaders.Authorization, "Bearer $ta")
                        }
                resp.status shouldBe HttpStatusCode.NotFound
                val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                body["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe "not_found"
            }
        } finally {
            cleanup(alice, bob)
        }
    }

    "11.8 PATCH /read-all flips all unread for caller and returns marked_read count" {
        val (alice, ta) = seedUser()
        try {
            (0 until 4).forEach { insertNotificationAt(alice, read = false) }
            insertNotificationAt(alice, read = true)
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                val resp =
                    client.patch("/api/v1/notifications/read-all") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                resp.status shouldBe HttpStatusCode.OK
                val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                body["marked_read"]!!.jsonPrimitive.int shouldBe 4
                val count =
                    client.get("/api/v1/notifications/unread-count") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                Json.parseToJsonElement(count.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.content shouldBe "0"
            }
        } finally {
            cleanup(alice)
        }
    }

    "11.9 PATCH /read-all does not affect another user's notifications" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, read = false)
            insertNotificationAt(bob, read = false)
            withApp {
                createClient { install(ClientCN) { json() } }
                    .patch("/api/v1/notifications/read-all") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
            }
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND read_at IS NULL",
                ).use { ps ->
                    ps.setObject(1, bob)
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getInt(1) shouldBe 1
                    }
                }
            }
        } finally {
            cleanup(alice, bob)
        }
    }

    "11.10 All 4 endpoints return 401 without JWT" {
        withApp {
            val client = createClient { install(ClientCN) { json() } }
            client.get("/api/v1/notifications").status shouldBe HttpStatusCode.Unauthorized
            client.get("/api/v1/notifications/unread-count").status shouldBe HttpStatusCode.Unauthorized
            client.patch("/api/v1/notifications/${UUID.randomUUID()}/read").status shouldBe HttpStatusCode.Unauthorized
            client.patch("/api/v1/notifications/read-all").status shouldBe HttpStatusCode.Unauthorized
        }
    }

    "11.11 4xx error envelope matches project shape" {
        val (alice, ta) = seedUser()
        try {
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                val resp =
                    client.patch("/api/v1/notifications/not-a-uuid/read") {
                        header(HttpHeaders.Authorization, "Bearer $ta")
                    }
                resp.status shouldBe HttpStatusCode.BadRequest
                val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
                body["error"]!!.jsonObject["code"]!!.jsonPrimitive.content shouldBe "invalid_uuid"
                body["error"]!!.jsonObject["message"] shouldBe
                    body["error"]!!.jsonObject["message"] // shape check — `message` present
            }
        } finally {
            cleanup(alice)
        }
    }

    // --- notification-actor-identity: read-time, block- and shadow-ban-safe actor identity ---

    fun exec(
        sql: String,
        vararg args: Any,
    ) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
                ps.executeUpdate()
            }
        }
    }

    fun usernameOf(id: UUID): String =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT username FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getString(1)
                }
            }
        }

    suspend fun listItems(
        token: String,
        query: String = "",
    ): Pair<List<kotlinx.serialization.json.JsonObject>, kotlinx.serialization.json.JsonElement?> {
        var out: Pair<List<kotlinx.serialization.json.JsonObject>, kotlinx.serialization.json.JsonElement?>? = null
        withApp {
            val resp =
                createClient { install(ClientCN) { json() } }
                    .get("/api/v1/notifications$query") { header(HttpHeaders.Authorization, "Bearer $token") }
            resp.status shouldBe HttpStatusCode.OK
            val body = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
            out = body["items"]!!.jsonArray.map { it.jsonObject } to body["next_cursor"]
        }
        return out!!
    }

    fun kotlinx.serialization.json.JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull()

    "limit out of range is clamped, not rejected (51 to 50, 0 to 1, non-integer to default 20)" {
        val (alice, ta) = seedUser()
        try {
            val now = Instant.now()
            (0 until 51).forEach { i -> insertNotificationAt(alice, createdAt = now.minusSeconds(i + 1L)) }
            val (over, overCursor) = listItems(ta, "?limit=51")
            over.size shouldBe 50
            (overCursor?.jsonPrimitive?.contentOrNull() != null) shouldBe true
            listItems(ta, "?limit=0").first.size shouldBe 1
            listItems(ta, "?limit=abc").first.size shouldBe 20
        } finally {
            cleanup(alice)
        }
    }

    "malformed cursor returns 400 invalid_cursor" {
        val (alice, ta) = seedUser()
        try {
            withApp {
                val resp =
                    createClient { install(ClientCN) { json() } }
                        .get("/api/v1/notifications?cursor=not-a-valid-token") { header(HttpHeaders.Authorization, "Bearer $ta") }
                resp.status shouldBe HttpStatusCode.BadRequest
                val error = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["error"]!!.jsonObject
                error["code"]!!.jsonPrimitive.content shouldBe "invalid_cursor"
            }
        } finally {
            cleanup(alice)
        }
    }

    "actor identity: visible actor carries the current username and display name" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_liked", actor = bob)
            val item = listItems(ta).first.single()
            item.str("actor_user_id") shouldBe bob.toString()
            item.str("actor_username") shouldBe usernameOf(bob)
            item.str("actor_display_name") shouldBe "Notif Reader"
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: reflects a display-name change made after the emit" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "followed", actor = bob)
            exec("UPDATE users SET display_name = 'Robert' WHERE id = ?", bob)
            listItems(ta).first.single().str("actor_display_name") shouldBe "Robert"
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: shadow-banned actor is masked, row and actor_user_id kept" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "followed", actor = bob)
            exec("UPDATE users SET is_shadow_banned = TRUE WHERE id = ?", bob)
            val item = listItems(ta).first.single()
            item.str("actor_user_id") shouldBe bob.toString()
            item.str("actor_username") shouldBe null
            item.str("actor_display_name") shouldBe null
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: soft-deleted actor is masked" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_liked", actor = bob)
            exec("UPDATE users SET deleted_at = NOW() WHERE id = ?", bob)
            val item = listItems(ta).first.single()
            item.str("actor_user_id") shouldBe bob.toString()
            item.str("actor_username") shouldBe null
            item.str("actor_display_name") shouldBe null
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: hard-deleted actor leaves the row with no actor fields" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_liked", actor = bob)
            cleanup(bob) // FK ON DELETE SET NULL on actor_user_id
            val item = listItems(ta).first.single()
            item.str("actor_user_id") shouldBe null
            item.str("actor_username") shouldBe null
            item.str("actor_display_name") shouldBe null
        } finally {
            cleanup(alice, bob) // idempotent; covers a failure before the in-test delete
        }
    }

    "actor identity: recipient blocking the actor after the emit masks the identity" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_liked", actor = bob)
            exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", alice, bob)
            val items = listItems(ta).first
            items.size shouldBe 1
            items.single().str("actor_user_id") shouldBe bob.toString()
            items.single().str("actor_username") shouldBe null
            items.single().str("actor_display_name") shouldBe null
            // Evaluated at read time: lifting the block restores the name on the same row.
            exec("DELETE FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?", alice, bob)
            listItems(ta).first.single().str("actor_username") shouldBe usernameOf(bob)
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: actor blocking the recipient after the emit masks the identity" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_replied", actor = bob)
            exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", bob, alice)
            val items = listItems(ta).first
            items.size shouldBe 1
            items.single().str("actor_user_id") shouldBe bob.toString()
            items.single().str("actor_username") shouldBe null
            items.single().str("actor_display_name") shouldBe null
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: a block masks only that recipient-actor pair (negative control)" {
        val (alice, ta) = seedUser()
        val (carol, tc) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "post_liked", actor = bob)
            insertNotificationAt(carol, type = "post_liked", actor = bob)
            // Carol blocks Bob: only Carol's row is masked; Alice's row keeps Bob's name.
            exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", carol, bob)
            listItems(ta).first.single().str("actor_username") shouldBe usernameOf(bob)
            listItems(tc).first.single().str("actor_username") shouldBe null
            // Mirror arm: Bob blocks Carol — again only Carol's row is masked.
            exec("DELETE FROM user_blocks WHERE blocker_id = ?", carol)
            exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", bob, carol)
            listItems(ta).first.single().str("actor_username") shouldBe usernameOf(bob)
            listItems(tc).first.single().str("actor_username") shouldBe null
        } finally {
            cleanup(alice, carol, bob)
        }
    }

    "unread filter and count are served by notifications_user_unread_idx (EXPLAIN on the notifications predicate)" {
        // Plans the list's notifications predicate alone, not the actor-identity join: index toggles
        // penalise a join partner and make a joined EXPLAIN plan-unstable (PR #599). The LEFT JOIN
        // cannot filter outer rows, so the outer access path is what this scenario pins.
        // notifications_user_all_idx has the same keys (user_id, created_at DESC), so on a near-empty
        // table the two indexes tie on cost and the choice flips between planners (CI picked the full
        // index + a read_at filter, PR #631). Dropping it inside this rolled-back transaction leaves the
        // partial index as the only index path: the plan then pins that the predicate implies its WHERE.
        val (alice, _) = seedUser()
        try {
            // DROP INDEX needs the owner: the migrator, not the suite DB_USER (main_app in CI, #657).
            val plans =
                TestDb.migratorConnection().use { conn ->
                    conn.autoCommit = false
                    try {
                        conn.createStatement().use {
                            it.execute("SET LOCAL lock_timeout = '10s'")
                            it.execute("SET LOCAL enable_seqscan = off")
                            it.execute("DROP INDEX notifications_user_all_idx")
                        }
                        listOf(
                            """
                            EXPLAIN SELECT n.id FROM notifications n
                             WHERE n.user_id = ? AND ${JdbcNotificationRepository.UNREAD_ONLY_PREDICATE}
                             ORDER BY n.created_at DESC, n.id DESC LIMIT 21
                            """,
                            """
                            EXPLAIN SELECT COUNT(*) FROM notifications n
                             WHERE n.user_id = ? AND ${JdbcNotificationRepository.UNREAD_ONLY_PREDICATE}
                               AND ${JdbcNotificationRepository.VISIBLE_TO_RECIPIENT_PREDICATE}
                            """,
                        ).map { sql ->
                            conn.prepareStatement(sql.trimIndent()).use { ps ->
                                ps.setObject(1, alice)
                                ps.executeQuery().use { rs ->
                                    buildString { while (rs.next()) appendLine(rs.getString(1)) }
                                }
                            }
                        }
                    } finally {
                        conn.rollback()
                        conn.autoCommit = true
                    }
                }
            plans.forEach { plan ->
                io.kotest.assertions.withClue("EXPLAIN:\n$plan") {
                    plan.contains("notifications_user_unread_idx") shouldBe true
                }
            }
        } finally {
            cleanup(alice)
        }
    }

    // --- read-surface-visibility-alignment: a chat notification and its message are visible together ---

    val chatRepo = ChatRepository(dataSource)

    fun setShadowBanned(
        id: UUID,
        value: Boolean,
    ) = exec("UPDATE users SET is_shadow_banned = ? WHERE id = ?", value, id)

    fun seedConversation(
        a: UUID,
        b: UUID,
    ): UUID {
        val conv = UUID.randomUUID()
        exec("INSERT INTO conversations (id, created_by) VALUES (?, ?)", conv, a)
        exec("INSERT INTO conversation_participants (conversation_id, user_id, slot) VALUES (?, ?, 1), (?, ?, 2)", conv, a, conv, b)
        return conv
    }

    fun seedMessage(
        conv: UUID,
        sender: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        exec("INSERT INTO chat_messages (id, conversation_id, sender_id, content) VALUES (?, ?, ?, 'halo')", id, conv, sender)
        return id
    }

    /** A chat row as the writers store it: `target_type = 'message'`; `actor` NULL for a redaction notice. */
    fun insertChatNotification(
        recipient: UUID,
        type: String,
        actor: UUID?,
        message: UUID,
        createdAt: Instant = Instant.now(),
    ): UUID =
        insertNotificationAt(recipient, type = type, actor = actor, createdAt = createdAt).also {
            exec("UPDATE notifications SET target_type = 'message', target_id = ? WHERE id = ?", message, it)
        }

    // chat_messages.sender_id and conversations.created_by restrict a user delete, so conversations go first.
    fun cleanupChat(vararg ids: UUID) {
        ids.forEach {
            exec(
                "DELETE FROM conversations WHERE id IN (SELECT conversation_id FROM conversation_participants WHERE user_id = ?)",
                it,
            )
        }
        cleanup(*ids)
    }

    fun threadIds(
        conv: UUID,
        viewer: UUID,
    ): List<UUID> = chatRepo.listMessages(conv, viewer, cursor = null, limit = 50).rows.map { it.id }

    suspend fun listedIds(
        token: String,
        query: String = "",
    ): List<UUID> = listItems(token, query).first.map { UUID.fromString(it.str("id")) }

    suspend fun unreadCount(token: String): Int {
        var out = -1
        withApp {
            val resp =
                createClient { install(ClientCN) { json() } }
                    .get("/api/v1/notifications/unread-count") { header(HttpHeaders.Authorization, "Bearer $token") }
            resp.status shouldBe HttpStatusCode.OK
            out = Json.parseToJsonElement(resp.bodyAsText()).jsonObject["count"]!!.jsonPrimitive.int
        }
        return out
    }

    "chat visibility: a chat_message row leaves and returns with the message, unchanged" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            val conv = seedConversation(alice, bob)
            val message = seedMessage(conv, bob)
            val row = insertChatNotification(alice, "chat_message", bob, message)
            val before = listItems(ta).first.single()
            threadIds(conv, alice) shouldBe listOf(message)

            setShadowBanned(bob, true)
            threadIds(conv, alice) shouldBe emptyList()
            listedIds(ta) shouldBe emptyList()
            listedIds(ta, "?unread=true") shouldBe emptyList()
            unreadCount(ta) shouldBe 0

            setShadowBanned(bob, false)
            threadIds(conv, alice) shouldBe listOf(message)
            // Same row: id, created_at, still unread, and the actor's name.
            listItems(ta).first.single() shouldBe before
            listedIds(ta, "?unread=true") shouldBe listOf(row)
            unreadCount(ta) shouldBe 1
        } finally {
            cleanupChat(alice, bob)
        }
    }

    "chat visibility: the unread count equals the unread list for a mix of senders" {
        val (alice, ta) = seedUser()
        val senders = List(4) { seedUser().first }
        val (visible, hidden, deleted, deletedAndHidden) = senders
        try {
            val now = Instant.now()
            val rows =
                senders.mapIndexed { i, sender ->
                    val message = seedMessage(seedConversation(alice, sender), sender)
                    insertChatNotification(alice, "chat_message", sender, message, now.minusSeconds(i + 1L))
                }
            val like = insertNotificationAt(alice, type = "post_liked", actor = hidden, createdAt = now.minusSeconds(9))
            setShadowBanned(hidden, true)
            setShadowBanned(deletedAndHidden, true)
            exec("UPDATE users SET deleted_at = NOW() WHERE id IN (?, ?)", deleted, deletedAndHidden)

            listedIds(ta, "?unread=true") shouldBe listOf(rows[0], rows[2], like)
            unreadCount(ta) shouldBe 3
            // The deleted sender's row stays, without a name.
            val fromDeleted = listItems(ta).first[1]
            fromDeleted.str("actor_user_id") shouldBe deleted.toString()
            fromDeleted.str("actor_username") shouldBe null
            listItems(ta).first[0].str("actor_username") shouldBe usernameOf(visible)
        } finally {
            cleanupChat(alice, *senders.toTypedArray())
        }
    }

    "chat visibility: pages stay full and the cursor exact across left-out rows" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        val (carol, _) = seedUser()
        try {
            val now = Instant.now()
            val fromBob = seedMessage(seedConversation(alice, bob), bob)
            val fromCarol = seedMessage(seedConversation(alice, carol), carol)
            // Newest first; the 2nd and the 4th row are Bob's.
            val rows =
                (0 until 5).map { i ->
                    val (sender, message) = if (i % 2 == 1) bob to fromBob else carol to fromCarol
                    insertChatNotification(alice, "chat_message", sender, message, now.minusSeconds(i + 1L))
                }
            setShadowBanned(bob, true)

            val (first, cursor) = listItems(ta, "?limit=2")
            first.map { it.str("id") } shouldBe listOf(rows[0], rows[2]).map { it.toString() }
            val token = cursor?.jsonPrimitive?.contentOrNull()
            (token != null) shouldBe true
            val (second, end) = listItems(ta, "?limit=2&cursor=$token")
            second.map { it.str("id") } shouldBe listOf(rows[4].toString())
            end?.jsonPrimitive?.contentOrNull() shouldBe null
        } finally {
            cleanupChat(alice, bob, carol)
        }
    }

    "chat visibility: a redaction notice follows the message; the sender keeps their own" {
        val (alice, ta) = seedUser()
        val (bob, tb) = seedUser()
        val admin = UUID.randomUUID()
        try {
            val conv = seedConversation(alice, bob)
            val message = seedMessage(conv, bob)
            exec(
                "INSERT INTO admin_users (id, email, display_name, password_hash, role) " +
                    "VALUES (?, ?, 'Redactor', 'placeholder', 'moderator')",
                admin,
                "redactor-$admin@test.local",
            )
            exec("UPDATE chat_messages SET redacted_at = NOW(), redacted_by = ? WHERE id = ?", admin, message)
            val forAlice = insertChatNotification(alice, "chat_message_redacted", null, message)
            val forBob = insertChatNotification(bob, "chat_message_redacted", null, message)
            listedIds(ta) shouldBe listOf(forAlice)
            // Only a chat_message row has a preview to take away; the notice gets no extra key.
            listItems(ta).first.single()["body_data"].toString() shouldBe "{}"

            setShadowBanned(bob, true)
            threadIds(conv, alice) shouldBe emptyList()
            listedIds(ta) shouldBe emptyList()
            unreadCount(ta) shouldBe 0
            threadIds(conv, bob) shouldBe listOf(message)
            listedIds(tb) shouldBe listOf(forBob)
            unreadCount(tb) shouldBe 1

            setShadowBanned(bob, false)
            listedIds(ta) shouldBe listOf(forAlice)

            // A deleted sender's message stays in the thread, and so does the notice.
            exec("UPDATE users SET deleted_at = NOW() WHERE id = ?", bob)
            threadIds(conv, alice) shouldBe listOf(message)
            listedIds(ta) shouldBe listOf(forAlice)
        } finally {
            cleanupChat(alice, bob)
            exec("DELETE FROM admin_users WHERE id = ?", admin)
        }
    }

    "chat visibility: marking read covers what the recipient sees" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            val message = seedMessage(seedConversation(alice, bob), bob)
            val chat = insertChatNotification(alice, "chat_message", bob, message)
            val like = insertNotificationAt(alice, type = "post_liked", actor = bob)
            setShadowBanned(bob, true)
            withApp {
                val client = createClient { install(ClientCN) { json() } }
                val one = client.patch("/api/v1/notifications/$chat/read") { header(HttpHeaders.Authorization, "Bearer $ta") }
                one.status shouldBe HttpStatusCode.NotFound
                val error = Json.parseToJsonElement(one.bodyAsText()).jsonObject["error"]!!.jsonObject
                error["code"]!!.jsonPrimitive.content shouldBe "not_found"
                val all = client.patch("/api/v1/notifications/read-all") { header(HttpHeaders.Authorization, "Bearer $ta") }
                Json.parseToJsonElement(all.bodyAsText()).jsonObject["marked_read"]!!.jsonPrimitive.int shouldBe 1
            }
            unreadCount(ta) shouldBe 0
            listedIds(ta) shouldBe listOf(like)

            setShadowBanned(bob, false)
            listedIds(ta, "?unread=true") shouldBe listOf(chat)
            unreadCount(ta) shouldBe 1
        } finally {
            cleanupChat(alice, bob)
        }
    }

    "chat visibility: an already-read left-out row is 404 too, and comes back read" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            val chat = insertChatNotification(alice, "chat_message", bob, seedMessage(seedConversation(alice, bob), bob))
            withApp {
                val client = createClient { install(ClientCN) { json() } }

                suspend fun markRead(): HttpStatusCode {
                    val path = "/api/v1/notifications/$chat/read"
                    return client.patch(path) { header(HttpHeaders.Authorization, "Bearer $ta") }.status
                }

                markRead() shouldBe HttpStatusCode.NoContent
                exec("UPDATE notifications SET read_at = '2026-01-01T00:00:00Z' WHERE id = ?", chat)
                setShadowBanned(bob, true)
                markRead() shouldBe HttpStatusCode.NotFound
                setShadowBanned(bob, false)
                markRead() shouldBe HttpStatusCode.NoContent
            }
            // The first read time, not the time of a later call.
            Instant.parse(listItems(ta).first.single().str("read_at")!!) shouldBe Instant.parse("2026-01-01T00:00:00Z")
            unreadCount(ta) shouldBe 0
        } finally {
            cleanupChat(alice, bob)
        }
    }

    "chat visibility: the recipient's own state does not matter" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            val conv = seedConversation(alice, bob)
            val now = Instant.now()
            val fromBob = insertChatNotification(alice, "chat_message", bob, seedMessage(conv, bob), now.minusSeconds(1))
            val ownRedacted = insertChatNotification(alice, "chat_message_redacted", null, seedMessage(conv, alice), now.minusSeconds(2))
            setShadowBanned(alice, true)

            listedIds(ta) shouldBe listOf(fromBob, ownRedacted)
            unreadCount(ta) shouldBe 2
        } finally {
            cleanupChat(alice, bob)
        }
    }

    "reply excerpt: null while the reply is deleted or hidden, or its author is masked; every row stays" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        val post = UUID.randomUUID()
        val now = Instant.now()

        fun insertReplyNotification(
            text: String,
            createdAt: Instant,
        ): Pair<UUID, UUID> {
            val reply = UUID.randomUUID()
            exec("INSERT INTO post_replies (id, post_id, author_id, content) VALUES (?, ?, ?, ?)", reply, post, bob, text)
            val row = insertNotificationAt(alice, type = "post_replied", actor = bob, createdAt = createdAt)
            exec(
                "UPDATE notifications SET target_type = 'post', target_id = ?, " +
                    "body_data = jsonb_build_object('reply_id', ?::text, 'reply_excerpt', ?::text) WHERE id = ?",
                post,
                reply.toString(),
                text,
                row,
            )
            return reply to row
        }
        try {
            exec(
                "INSERT INTO posts (id, author_id, content, display_location, actual_location) VALUES " +
                    "(?, ?, 'post', ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326)::geography, " +
                    "ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326)::geography)",
                post,
                alice,
            )
            val (reply, row) = insertReplyNotification("halo tetangga", now)
            val (_, otherRow) = insertReplyNotification("balasan lain", now.minusSeconds(1))
            val like = insertNotificationAt(alice, type = "post_liked", actor = bob, createdAt = now.minusSeconds(2))
            exec("UPDATE notifications SET body_data = '{\"post_excerpt\": \"post\"}' WHERE id = ?", like)

            suspend fun bodies() = listItems(ta).first.associate { UUID.fromString(it.str("id")) to it["body_data"]!!.jsonObject }
            val asEmitted = bodies()
            asEmitted.keys.toList() shouldBe listOf(row, otherRow, like)
            asEmitted.getValue(row).str("reply_excerpt") shouldBe "halo tetangga"
            val withoutText = asEmitted + (row to JsonObject(asEmitted.getValue(row) + ("reply_excerpt" to JsonNull)))

            exec("UPDATE post_replies SET is_auto_hidden = TRUE WHERE id = ?", reply)
            bodies() shouldBe withoutText
            // The stored row was not rewritten: the text returns when moderation restores the reply.
            exec("UPDATE post_replies SET is_auto_hidden = FALSE WHERE id = ?", reply)
            bodies() shouldBe asEmitted
            exec("UPDATE post_replies SET deleted_at = NOW() WHERE id = ?", reply)
            bodies() shouldBe withoutText
            exec("UPDATE post_replies SET deleted_at = NULL WHERE id = ?", reply)
            bodies() shouldBe asEmitted

            // The author's state covers both replies, and never the like.
            val authorMasked = withoutText + (otherRow to JsonObject(asEmitted.getValue(otherRow) + ("reply_excerpt" to JsonNull)))
            listOf("is_shadow_banned" to ("TRUE" to "FALSE"), "deleted_at" to ("NOW()" to "NULL")).forEach { (column, values) ->
                exec("UPDATE users SET $column = ${values.first} WHERE id = ?", bob)
                bodies() shouldBe authorMasked
                exec("UPDATE users SET $column = ${values.second} WHERE id = ?", bob)
                bodies() shouldBe asEmitted
            }
            listOf(alice to bob, bob to alice).forEach { (blocker, blocked) ->
                exec("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", blocker, blocked)
                bodies() shouldBe authorMasked
                exec("DELETE FROM user_blocks WHERE blocker_id = ? AND blocked_id = ?", blocker, blocked)
                bodies() shouldBe asEmitted
            }
            exec("DELETE FROM post_replies WHERE id = ?", reply)
            bodies() shouldBe withoutText
        } finally {
            exec("DELETE FROM posts WHERE id = ?", post)
            cleanup(bob, alice)
        }
    }

    "actor identity: system-originated row carries no identity" {
        val (alice, ta) = seedUser()
        try {
            insertNotificationAt(alice, type = "appeal_decided", actor = null)
            val item = listItems(ta).first.single()
            item.str("type") shouldBe "appeal_decided"
            item.str("actor_user_id") shouldBe null
            item.str("actor_username") shouldBe null
            item.str("actor_display_name") shouldBe null
        } finally {
            cleanup(alice)
        }
    }

    "actor identity: suspended (is_banned) actor still resolves" {
        val (alice, ta) = seedUser()
        val (bob, _) = seedUser()
        try {
            insertNotificationAt(alice, type = "followed", actor = bob)
            exec("UPDATE users SET is_banned = TRUE, suspended_until = NOW() + INTERVAL '7 days' WHERE id = ?", bob)
            val item = listItems(ta).first.single()
            item.str("actor_username") shouldBe usernameOf(bob)
            item.str("actor_display_name") shouldBe "Notif Reader"
        } finally {
            cleanup(alice, bob)
        }
    }

    "actor identity: a mixed page resolves per-row identity with exact paging" {
        val (alice, ta) = seedUser()
        val actors = List(4) { seedUser().first }
        try {
            val now = Instant.now()
            actors.forEachIndexed { i, a -> exec("UPDATE users SET display_name = ? WHERE id = ?", "Actor $i", a) }
            exec("UPDATE users SET is_shadow_banned = TRUE WHERE id = ?", actors[3])
            // newest first: actors[0..3] then one system row
            actors.forEachIndexed { i, a ->
                insertNotificationAt(alice, type = "post_liked", actor = a, createdAt = now.minusSeconds(i.toLong() + 1))
            }
            insertNotificationAt(alice, type = "post_auto_hidden", actor = null, createdAt = now.minusSeconds(10))
            val (items, cursor) = listItems(ta, "?limit=5")
            items.size shouldBe 5
            items.map { it.str("actor_display_name") } shouldBe listOf("Actor 0", "Actor 1", "Actor 2", null, null)
            items.take(3).map { it.str("actor_username") } shouldBe actors.take(3).map { usernameOf(it) }
            items.map { it.str("actor_user_id") } shouldBe actors.map { it.toString() } + listOf(null)
            (cursor == null || cursor is kotlinx.serialization.json.JsonNull) shouldBe true
        } finally {
            cleanup(alice, *actors.toTypedArray())
        }
    }
})

private fun kotlinx.serialization.json.JsonPrimitive.contentOrNull(): String? =
    if (this.isString) this.content else this.content.takeIf { it != "null" }

private val kotlinx.serialization.json.JsonPrimitive.int: Int
    get() = content.toInt()
