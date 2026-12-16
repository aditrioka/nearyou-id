package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import id.nearyou.app.admin.SuspensionUnbanWorker
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.sql.Connection
import java.time.LocalDate
import java.util.UUID

/**
 * Database-dependent smoke test for V47 (`V47__main_app_runtime_role.sql`, #657,
 * database-role-separation). The main API pool connects as `main_app`:
 *
 *   - V47 is applied; `main_app` has no elevated attribute and no role membership.
 *   - Every table the migrator owns in public (extension members aside) is granted DML, except
 *     admin_actions_log and, since V50, deletion_log (SELECT + INSERT only) and
 *     flyway_schema_history (nothing); views SELECT.
 *   - As `main_app`: DML on posts works; UPDATE / DELETE / TRUNCATE on the audit log, reading the
 *     Flyway history, DDL in public, switching the V43 guard off (DISABLE / DROP TRIGGER, replacing
 *     its function) and `SET session_replication_role` are all refused with 42501.
 *   - A table the migrator creates after V47 is granted by default privileges.
 *   - Re-applying the V47 file is clean and keeps the login and the grants.
 *
 * Everything `main_app` writes runs in rolled-back transactions; the migrator's probe table and
 * the re-apply run in rolled-back transactions too (GRANT / ALTER DEFAULT PRIVILEGES are
 * transactional), so the shared test database keeps no residue.
 */
@Tags("database")
class MigrationV47SmokeTest : StringSpec({

    val migrator = autoClose(TestDb.migratorPool())

    val migrationSql =
        MigrationV47SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V47__main_app_runtime_role.sql")!!
            .bufferedReader()
            .use { it.readText() }

    beforeSpec {
        // The project bootstrap does this for local DBs already; repeat so the spec runs alone.
        TestDb.ensureMainAppLogin()
    }

    fun <T> rolledBack(
        conn: Connection,
        block: (Connection) -> T,
    ): T {
        conn.autoCommit = false
        try {
            return block(conn)
        } finally {
            conn.rollback()
            conn.autoCommit = true
        }
    }

    fun <T> asMainApp(block: (Connection) -> T): T = TestDb.mainAppConnection().use { rolledBack(it, block) }

    fun <T> asMigrator(block: (Connection) -> T): T = migrator.connection.use { rolledBack(it, block) }

    fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    fun Connection.strings(sql: String): List<String> =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }

    // has_table_privilege with a privilege list is true when ANY one is held: check each.
    fun Connection.holdsAll(
        table: String,
        privileges: String,
    ): Boolean =
        strings(
            "SELECT bool_and(has_table_privilege('main_app', '$table', p))::text " +
                "FROM unnest(string_to_array('$privileges', ', ')) p",
        ) == listOf("true")

    // Each refusal runs alone in a fresh rolled-back main_app transaction (a failed statement
    // aborts the transaction it ran in).
    fun refusedAsMainApp(sql: String): String = asMainApp { conn -> shouldThrow<PSQLException> { conn.exec(sql) }.sqlState }

    // Owned relations in public, extension members aside: what V47's loop grants on.
    val ownedRelations =
        """
        SELECT c.relname || ':' || c.relkind::text
          FROM pg_class c
         WHERE c.relnamespace = 'public'::regnamespace
           AND c.relkind IN ('r', 'p', 'v', 'm')
           AND pg_get_userbyid(c.relowner) = current_user
           AND NOT EXISTS (SELECT 1 FROM pg_depend d
                            WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')
        """.trimIndent()

    "V47 is applied; main_app has no elevated attribute and no membership" {
        asMigrator { conn ->
            conn.strings("SELECT success::text FROM flyway_schema_history WHERE version = '47'") shouldBe listOf("true")
            conn.strings(
                "SELECT concat_ws(',', rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls) " +
                    "FROM pg_roles WHERE rolname = 'main_app'",
            ) shouldBe listOf("f,f,f,f,f")
            conn.strings(
                "SELECT r.rolname FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.roleid " +
                    "WHERE m.member = 'main_app'::regrole",
            ).shouldBeEmpty()
            conn.strings(
                "SELECT c.relname FROM pg_class c WHERE c.relowner = 'main_app'::regrole",
            ).shouldBeEmpty()
            // No CREATE anywhere: not on a schema (extensions, private, public …), not on the database.
            conn.strings(
                "SELECT n.nspname FROM pg_namespace n WHERE has_schema_privilege('main_app', n.oid, 'CREATE')",
            ).shouldBeEmpty()
            conn.strings(
                "SELECT has_database_privilege('main_app', current_database(), 'CREATE')::text",
            ) shouldBe listOf("false")
        }
    }

    // The same one-row check the CI parity lane (PG17) and the staging smoke run.
    "dev/scripts/main-app-role-check.sql reports ok" {
        val checkSql = java.io.File("../../dev/scripts/main-app-role-check.sql").readText()
        asMigrator { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(checkSql).use { rs ->
                    rs.next() shouldBe true
                    rs.getInt("tables_missing_dml") shouldBe 0
                    rs.getInt("excess_grants") shouldBe 0
                    rs.getBoolean("ok") shouldBe true
                }
            }
            // A stray grant flips it.
            conn.exec("GRANT TRUNCATE ON posts TO main_app")
            conn.createStatement().use { st ->
                st.executeQuery(checkSql).use { rs ->
                    rs.next() shouldBe true
                    rs.getBoolean("ok") shouldBe false
                }
            }
        }
    }

    // database-role-separation § "CI connects the suites as main_app".
    "in CI the suites connect as main_app".config(enabledIf = { System.getenv("CI") == "true" }) {
        java.sql.DriverManager.getConnection(TestDb.url, TestDb.user, TestDb.password).use { conn ->
            conn.strings("SELECT current_user") shouldBe listOf(TestDb.MAIN_APP)
        }
    }

    "V47 refuses an existing main_app that is elevated or a member of another role" {
        for (elevate in listOf("ALTER ROLE main_app CREATEDB", "GRANT pg_read_all_data TO main_app")) {
            asMigrator { conn ->
                conn.exec(elevate)
                val ex = shouldThrow<PSQLException> { conn.exec(migrationSql) }
                ex.message!! shouldContain "main_app has an elevated attribute or a role membership"
            }
        }
    }

    "every owned table but the two append-only logs and Flyway history grants DML; views SELECT" {
        asMigrator { conn ->
            val relations = conn.strings(ownedRelations)
            relations.size shouldBeGreaterThan 30
            val missing =
                relations.filter { entry ->
                    val (name, kind) = entry.split(':')
                    val wanted =
                        when {
                            name == "flyway_schema_history" -> return@filter false
                            name == "admin_actions_log" || name == "deletion_log" -> return@filter false
                            kind == "v" || kind == "m" -> "SELECT"
                            else -> "SELECT, INSERT, UPDATE, DELETE"
                        }
                    !conn.holdsAll("public.$name", wanted)
                }
            missing.shouldBeEmpty()
            conn.strings(
                "SELECT concat_ws(',', has_table_privilege('main_app', 'admin_actions_log', 'SELECT'), " +
                    "has_table_privilege('main_app', 'admin_actions_log', 'INSERT'), " +
                    "has_table_privilege('main_app', 'admin_actions_log', 'UPDATE'), " +
                    "has_table_privilege('main_app', 'admin_actions_log', 'DELETE'), " +
                    "has_table_privilege('main_app', 'admin_actions_log', 'TRUNCATE'), " +
                    "has_table_privilege('main_app', 'flyway_schema_history', " +
                    "'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER'))",
            ) shouldBe listOf("t,t,f,f,f,f")
        }
    }

    "as main_app, SELECT, INSERT, UPDATE and DELETE on posts work" {
        asMainApp { conn ->
            conn.strings("SELECT current_user") shouldBe listOf(TestDb.MAIN_APP)
            val author = UUID.randomUUID()
            conn.prepareStatement(
                "INSERT INTO users (id, username, display_name, date_of_birth, invite_code_prefix) VALUES (?, ?, ?, ?, ?)",
            ).use { ps ->
                ps.setObject(1, author)
                ps.setString(2, "v47_${author.toString().take(8)}")
                ps.setString(3, "V47 smoke")
                ps.setObject(4, LocalDate.of(1990, 1, 1))
                ps.setString(5, "v47${author.toString().take(5)}")
                ps.executeUpdate()
            }
            val post = UUID.randomUUID()
            conn.prepareStatement(
                """
                INSERT INTO posts (id, author_id, content, display_location, actual_location)
                VALUES (?, ?, 'v47 smoke', ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326)::geography,
                        ST_SetSRID(ST_MakePoint(106.8, -6.2), 4326)::geography)
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, post)
                ps.setObject(2, author)
                ps.executeUpdate()
            }
            conn.exec("UPDATE posts SET content = 'v47 edited' WHERE id = '$post'")
            conn.strings("SELECT content FROM posts WHERE id = '$post'") shouldBe listOf("v47 edited")
            conn.prepareStatement("DELETE FROM posts WHERE id = ?").use { ps ->
                ps.setObject(1, post)
                ps.executeUpdate() shouldBe 1
            }
        }
    }

    "as main_app, the audit log takes INSERT and SELECT but refuses UPDATE, DELETE and TRUNCATE" {
        val id = UUID.randomUUID()
        val insert =
            "INSERT INTO admin_actions_log (id, admin_id, action_type, reason) " +
                "VALUES ('$id', '${SuspensionUnbanWorker.SYSTEM_ACTOR_ID}', 'v47_smoke', 'original')"
        asMainApp { conn ->
            conn.exec(insert)
            conn.strings("SELECT reason FROM admin_actions_log WHERE id = '$id'") shouldBe listOf("original")
        }
        listOf(
            "UPDATE admin_actions_log SET reason = 'rewritten' WHERE id = '$id'",
            "DELETE FROM admin_actions_log WHERE id = '$id'",
            "TRUNCATE admin_actions_log",
        ).forEach { sql -> refusedAsMainApp(sql) shouldBe "42501" }
    }

    "as main_app, the Flyway history, DDL and every V43 guard bypass are refused" {
        listOf(
            "SELECT count(*) FROM flyway_schema_history",
            "CREATE TABLE public.v47_main_app_probe (id INT)",
            "ALTER TABLE admin_actions_log DISABLE TRIGGER admin_actions_log_immutable",
            "DROP TRIGGER admin_actions_log_immutable ON admin_actions_log",
            "CREATE OR REPLACE FUNCTION admin_actions_log_reject_mutation() RETURNS trigger " +
                "LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END'",
            "SET session_replication_role = replica",
        ).forEach { sql -> refusedAsMainApp(sql) shouldBe "42501" }
        asMigrator { conn ->
            conn.strings(
                "SELECT tgname || ':' || tgenabled::text FROM pg_trigger " +
                    "WHERE tgrelid = 'admin_actions_log'::regclass AND NOT tgisinternal",
            ) shouldContainExactlyInAnyOrder listOf("admin_actions_log_immutable:O", "admin_actions_log_no_truncate:O")
        }
    }

    "a table the migrator creates after V47 is granted by default privileges" {
        asMigrator { conn ->
            conn.exec("CREATE TABLE public.v47_default_privileges_probe (id INT)")
            conn.holdsAll("public.v47_default_privileges_probe", "SELECT, INSERT, UPDATE, DELETE") shouldBe true
        }
    }

    "re-applying the V47 file is clean and keeps the login, the password and, with V50 after it, the grants" {
        asMigrator { conn ->
            // pg_authid is superuser-only: the CI and local migrator is the container's superuser.
            val passwordHash = "SELECT rolpassword FROM pg_authid WHERE rolname = 'main_app'"
            val before = conn.strings(passwordHash)
            conn.exec(migrationSql)
            conn.strings("SELECT rolcanlogin::text FROM pg_roles WHERE rolname = 'main_app'") shouldBe listOf("true")
            conn.strings(passwordHash) shouldBe before
            conn.holdsAll("posts", "SELECT, INSERT, UPDATE, DELETE") shouldBe true
            conn.strings(
                "SELECT has_table_privilege('main_app', 'admin_actions_log', 'UPDATE')::text",
            ) shouldBe listOf("false")
            // V47 grants DML on deletion_log again: only V50 takes it away.
            conn.exec(
                MigrationV47SmokeTest::class.java.classLoader
                    .getResourceAsStream("db/migration/V50__deletion_log_append_only.sql")!!
                    .bufferedReader()
                    .readText(),
            )
            conn.strings(
                "SELECT has_table_privilege('main_app', 'deletion_log', p)::text " +
                    "FROM unnest(ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE', 'TRUNCATE']) WITH ORDINALITY AS t(p, n) ORDER BY n",
            ) shouldBe listOf("true", "true", "false", "false", "false")
        }
    }
})
