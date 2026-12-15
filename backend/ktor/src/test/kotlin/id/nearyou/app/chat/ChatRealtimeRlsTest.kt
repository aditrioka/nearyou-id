package id.nearyou.app.chat

import id.nearyou.app.TestDb
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.postgresql.util.PSQLException
import java.io.File
import java.sql.Connection
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

/**
 * The realtime private-channel policy `participants_can_subscribe ON realtime.messages`, as
 * `V45__realtime_participant_check.sql` installs it (#661), evaluated the way Supabase Realtime evaluates
 * a join: as `authenticated`, with the token's claims in `request.jwt.claims` and the topic in
 * `realtime.topic`.
 *
 * Plain Postgres has no Supabase surface, so each test builds it inside a transaction that is rolled
 * back (the shared test database is left untouched): the `realtime` / `auth` schemas with Supabase's own
 * `realtime.topic()` and `auth.jwt()` bodies, and an `authenticated` role holding exactly what Supabase
 * gives it there (read on staging 2026-12-13). It holds nothing in `public`, as V44 requires; the old
 * version of this test granted its stand-in role SELECT on the chat tables, which hid #661. Then it runs
 * the V45 file itself, so the grants and the policy under test are the migration's, not a copy.
 *
 * No error counts as a deny: a policy that `authenticated` cannot evaluate fails the test.
 * Covers the mandatory RLS set (`openspec/project.md` § Coding Conventions; docs/05 § RLS Policy with
 * Regex Guard; `chat-conversations` § Realtime RLS test set).
 */
@Tags("database")
class ChatRealtimeRlsTest : StringSpec({

    // Builds Supabase's realtime schema, roles and V45 in a rolled-back txn, then SET ROLE authenticated:
    // owner work, so the migrator, not the suite DB_USER (main_app in CI, #657).
    val dataSource = autoClose(TestDb.migratorPool(maxPoolSize = 4))

    val v45Sql =
        ChatRealtimeRlsTest::class.java.classLoader
            .getResourceAsStream("db/migration/V45__realtime_participant_check.sql")!!
            .bufferedReader()
            .use { it.readText() }

    // Tests run from backend/ktor; the check lives with the other provisioning SQL in dev/scripts.
    val postureCheckSql = File("../../dev/scripts/supabase-api-roles-check.sql").readText()

    fun Connection.exec(vararg sql: String) = createStatement().use { st -> sql.forEach { st.execute(it) } }

    fun Connection.bool(sql: String): Boolean =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                rs.next() shouldBe true
                rs.getBoolean(1)
            }
        }

    fun Connection.text(sql: String): String =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                rs.next() shouldBe true
                rs.getString(1)
            }
        }

    // Supabase's realtime surface and API roles, then V45 (re-applied: it is idempotent).
    fun Connection.supabaseRealtimeWithV45() =
        exec(
            "SET LOCAL lock_timeout = '5s'",
            "CREATE SCHEMA IF NOT EXISTS realtime",
            "CREATE SCHEMA IF NOT EXISTS auth",
            "CREATE TABLE IF NOT EXISTS realtime.messages (id UUID PRIMARY KEY DEFAULT gen_random_uuid(), topic TEXT NOT NULL)",
            "ALTER TABLE realtime.messages ENABLE ROW LEVEL SECURITY",
            """
            CREATE OR REPLACE FUNCTION realtime.topic() RETURNS TEXT LANGUAGE SQL STABLE
                AS ${'$'}${'$'} SELECT nullif(current_setting('realtime.topic', true), '')::TEXT ${'$'}${'$'}
            """.trimIndent(),
            """
            CREATE OR REPLACE FUNCTION auth.jwt() RETURNS JSONB LANGUAGE SQL STABLE AS ${'$'}${'$'}
                SELECT coalesce(
                    nullif(current_setting('request.jwt.claim', true), ''),
                    nullif(current_setting('request.jwt.claims', true), '')
                )::JSONB
            ${'$'}${'$'}
            """.trimIndent(),
            """
            DO ${'$'}${'$'} BEGIN
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN CREATE ROLE anon NOLOGIN; END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
                    CREATE ROLE authenticated NOLOGIN;
                END IF;
            END ${'$'}${'$'}
            """.trimIndent(),
            "GRANT USAGE ON SCHEMA public, realtime, auth TO anon, authenticated",
            "GRANT SELECT, INSERT ON realtime.messages TO anon, authenticated",
            "GRANT EXECUTE ON FUNCTION realtime.topic(), auth.jwt() TO anon, authenticated",
            v45Sql,
        )

    fun inRolledBackTx(block: (Connection) -> Unit) =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                conn.supabaseRealtimeWithV45()
                block(conn)
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }

    fun Connection.seedUser(shadowBanned: Boolean = false): UUID {
        val id = UUID.randomUUID()
        val short = id.toString().replace("-", "").take(8)
        prepareStatement(
            """
            INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix, is_shadow_banned)
            VALUES (?, ?, 'RLS Tester', ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, id)
            ps.setString(2, "rls_$short")
            ps.setDate(3, Date.valueOf(LocalDate.of(1995, 3, 14)))
            ps.setString(4, "r${short.take(7)}")
            ps.setBoolean(5, shadowBanned)
            ps.executeUpdate()
        }
        return id
    }

    // A conversation with these active participants (slots 1, 2) plus, optionally, one who left.
    fun Connection.seedConversation(
        vararg active: UUID,
        leaver: UUID? = null,
    ): UUID {
        val id = UUID.randomUUID()
        prepareStatement("INSERT INTO conversations (id, created_by) VALUES (?, ?)").use { ps ->
            ps.setObject(1, id)
            ps.setObject(2, active.first())
            ps.executeUpdate()
        }
        val rows = active.mapIndexed { i, user -> Triple(user, i + 1, false) } + listOfNotNull(leaver?.let { Triple(it, 2, true) })
        rows.forEach { (user, slot, left) ->
            prepareStatement(
                "INSERT INTO conversation_participants (conversation_id, user_id, slot, left_at) " +
                    "VALUES (?, ?, ?, CASE WHEN ? THEN NOW() END)",
            ).use { ps ->
                ps.setObject(1, id)
                ps.setObject(2, user)
                ps.setInt(3, slot)
                ps.setBoolean(4, left)
                ps.executeUpdate()
            }
        }
        return id
    }

    /**
     * How many `realtime.messages` rows on [topic] the join of [topic] by a token for [sub] may read: the
     * Realtime decision (1 = allowed). The message row is written as the superuser, which bypasses RLS.
     * [topic] is what Realtime puts in `realtime.topic` ("" = none: `realtime.topic()` is then NULL).
     * [sub] null = a token without a `sub` claim; [role] = the token's role, which Realtime switches to.
     */
    fun Connection.joinAs(
        sub: UUID?,
        topic: String,
        role: String = "authenticated",
    ): Int {
        prepareStatement("INSERT INTO realtime.messages (topic) VALUES (?)").use { ps ->
            ps.setString(1, topic)
            ps.executeUpdate()
        }
        prepareStatement("SELECT set_config('request.jwt.claims', ?, true), set_config('realtime.topic', ?, true)").use { ps ->
            ps.setString(1, if (sub == null) """{"role":"$role"}""" else """{"sub":"$sub","role":"$role"}""")
            ps.setString(2, topic)
            ps.executeQuery().close()
        }
        exec("SET LOCAL ROLE $role")
        // An error aborts the transaction, which is rolled back anyway: no RESET ROLE in a finally.
        val visible =
            prepareStatement("SELECT count(*) FROM realtime.messages WHERE topic = ?").use { ps ->
                ps.setString(1, topic)
                ps.executeQuery().use { rs ->
                    rs.next() shouldBe true
                    rs.getInt(1)
                }
            }
        exec("RESET ROLE")
        return visible
    }

    // -------- Root cause (#661) --------

    "before V45: V15's policy cannot be evaluated by authenticated (42501 on conversation_participants)" {
        inRolledBackTx { conn ->
            val member = conn.seedUser()
            val conv = conn.seedConversation(member)
            // V15's body, verbatim: an EXISTS subquery on a table `authenticated` may not SELECT.
            conn.exec(
                "DROP POLICY participants_can_subscribe ON realtime.messages",
                """
                CREATE POLICY participants_can_subscribe ON realtime.messages
                FOR SELECT USING (
                    realtime.topic() ~ '^conversation:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                    AND EXISTS (
                        SELECT 1 FROM public.conversation_participants cp
                        WHERE cp.conversation_id = (split_part(realtime.topic(), ':', 2))::uuid
                            AND cp.user_id = ((auth.jwt()->>'sub')::uuid)
                            AND cp.left_at IS NULL
                    )
                )
                """.trimIndent(),
            )
            val error = shouldThrow<PSQLException> { conn.joinAs(member, "conversation:$conv") }
            error.sqlState shouldBe "42501"
            error.message!! shouldContain "conversation_participants"
        }
    }

    // -------- V45's shape --------

    "V45 is applied; the function is SECURITY DEFINER with a pinned search_path and only authenticated runs it" {
        inRolledBackTx { conn ->
            conn.bool("SELECT success FROM flyway_schema_history WHERE version = '45'") shouldBe true
            val fn = "'private.caller_is_active_participant(uuid)'::regprocedure"
            conn.bool("SELECT prosecdef FROM pg_proc WHERE oid = $fn") shouldBe true
            conn.text("SELECT array_to_string(proconfig, ',') FROM pg_proc WHERE oid = $fn") shouldBe "search_path=\"\""
            // pg_temp is searched for types even under an empty search_path, so the body's cast stays schema-qualified.
            conn.bool("SELECT prosrc LIKE '%::pg_catalog.uuid%' FROM pg_proc WHERE oid = $fn") shouldBe true
            conn.bool(
                "SELECT proowner = (SELECT relowner FROM pg_class WHERE oid = 'public.flyway_schema_history'::regclass) " +
                    "FROM pg_proc WHERE oid = $fn",
            ) shouldBe true
            conn.bool("SELECT has_function_privilege('public', $fn, 'EXECUTE')") shouldBe false
            conn.bool("SELECT has_function_privilege('anon', $fn, 'EXECUTE')") shouldBe false
            conn.bool("SELECT has_function_privilege('authenticated', $fn, 'EXECUTE')") shouldBe true
            conn.bool("SELECT has_schema_privilege('authenticated', 'private', 'USAGE')") shouldBe true
            // The fix is not a table grant: authenticated still reads no chat table.
            listOf("conversation_participants", "conversations", "users").forEach { table ->
                conn.bool("SELECT has_table_privilege('authenticated', 'public.$table', 'SELECT')") shouldBe false
            }
            // TO authenticated, regex first, then the function; no table read, no shadow-ban clause.
            conn.text(
                "SELECT array_to_string(ARRAY(SELECT rolname FROM pg_roles WHERE oid = ANY(polroles)), ',') " +
                    "FROM pg_policy WHERE polrelid = 'realtime.messages'::regclass AND polname = 'participants_can_subscribe'",
            ) shouldBe "authenticated"
            val body =
                conn.text(
                    "SELECT pg_get_expr(polqual, polrelid) FROM pg_policy " +
                        "WHERE polrelid = 'realtime.messages'::regclass AND polname = 'participants_can_subscribe'",
                )
            body shouldContain "private.caller_is_active_participant"
            body shouldNotContain "conversation_participants"
            body shouldNotContain "is_shadow_banned"
            (body.indexOf("realtime.topic() ~") in 0 until body.indexOf("caller_is_active_participant")) shouldBe true
        }
    }

    "the posture check allows authenticated on the V45 function and flags any other API-role grant in private" {
        inRolledBackTx { conn ->
            fun privateGrants(): Int =
                conn.createStatement().use { st ->
                    st.executeQuery(postureCheckSql).use { rs ->
                        rs.next() shouldBe true
                        rs.getInt("private_routine_grants")
                    }
                }
            privateGrants() shouldBe 0
            conn.exec("GRANT EXECUTE ON FUNCTION private.caller_is_active_participant(uuid) TO anon")
            privateGrants() shouldBe 1
            conn.exec(
                "CREATE FUNCTION private.v45_probe_fn() RETURNS INT LANGUAGE SQL AS 'SELECT 1'",
                "GRANT EXECUTE ON FUNCTION private.v45_probe_fn() TO authenticated",
            )
            privateGrants() shouldBe 2
            // NULL-safe allowlist: were the V45 function renamed, authenticated's EXECUTE on it would count.
            conn.exec("ALTER FUNCTION private.caller_is_active_participant(uuid) RENAME TO v45_renamed")
            privateGrants() shouldBe 3
            // Default privileges in schema private count too.
            val defaultAclGrants = {
                conn.createStatement().use { st ->
                    st.executeQuery(postureCheckSql).use { rs ->
                        rs.next() shouldBe true
                        rs.getInt("default_acl_grants")
                    }
                }
            }
            val before = defaultAclGrants()
            conn.exec("ALTER DEFAULT PRIVILEGES IN SCHEMA private GRANT EXECUTE ON FUNCTIONS TO authenticated")
            defaultAclGrants() shouldBe before + 1
        }
    }

    // -------- The join decision --------

    "JWT sub not in users denies" {
        inRolledBackTx { conn ->
            val conv = conn.seedConversation(conn.seedUser())
            conn.joinAs(UUID.randomUUID(), "conversation:$conv") shouldBe 0
        }
    }

    "a user who is not a participant of the conversation is denied" {
        inRolledBackTx { conn ->
            val outsider = conn.seedUser()
            val conv = conn.seedConversation(conn.seedUser(), conn.seedUser())
            // A participant of another conversation, too: membership is per conversation.
            conn.seedConversation(outsider)
            conn.joinAs(outsider, "conversation:$conv") shouldBe 0
        }
    }

    "a participant who left (left_at set) is denied" {
        inRolledBackTx { conn ->
            val leaver = conn.seedUser()
            val conv = conn.seedConversation(conn.seedUser(), leaver = leaver)
            conn.joinAs(leaver, "conversation:$conv") shouldBe 0
        }
    }

    "malformed, empty, invalid-UUID and injection topics are denied by the regex guard" {
        inRolledBackTx { conn ->
            val member = conn.seedUser()
            val conv = conn.seedConversation(member)
            listOf(
                "conversation",
                "conversation:",
                "",
                "conversation:not-a-uuid",
                "conversation:${conv.toString().uppercase()}",
                "conversation:$conv:extra",
                "conversation:'; DROP TABLE conversations; --",
            ).forEach { topic -> conn.joinAs(member, topic) shouldBe 0 }
            conn.bool("SELECT to_regclass('public.conversations') IS NOT NULL") shouldBe true
        }
    }

    // The policy is TO authenticated: an anon token has no policy to pass, and nothing errors.
    "an anon token, and a token without a sub, are denied without an error" {
        inRolledBackTx { conn ->
            val member = conn.seedUser()
            val conv = conn.seedConversation(member)
            conn.joinAs(member, "conversation:$conv", role = "anon") shouldBe 0
            conn.joinAs(null, "conversation:$conv") shouldBe 0
        }
    }

    "an active participant is allowed" {
        inRolledBackTx { conn ->
            val a = conn.seedUser()
            val b = conn.seedUser()
            val conv = conn.seedConversation(a, b)
            conn.joinAs(a, "conversation:$conv") shouldBe 1
            conn.joinAs(b, "conversation:$conv") shouldBe 2 // its own row plus a's
        }
    }

    // chat-foundation D9: shadow-banned users keep their own realtime view (publish side hides them).
    "a shadow-banned active participant is allowed" {
        inRolledBackTx { conn ->
            val banned = conn.seedUser(shadowBanned = true)
            val conv = conn.seedConversation(banned, conn.seedUser())
            conn.joinAs(banned, "conversation:$conv") shouldBe 1
        }
    }

    // History stays readable after a block (docs/02); the send path rejects new messages, so none is published.
    "an active participant in a blocked pair is allowed" {
        inRolledBackTx { conn ->
            val a = conn.seedUser()
            val b = conn.seedUser()
            val conv = conn.seedConversation(a, b)
            conn.prepareStatement("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)").use { ps ->
                ps.setObject(1, b)
                ps.setObject(2, a)
                ps.executeUpdate()
            }
            conn.joinAs(a, "conversation:$conv") shouldBe 1
        }
    }
})
