package id.nearyou.app.infra.db

import id.nearyou.app.TestDb
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.io.File
import java.sql.Connection
import java.time.OffsetDateTime

/**
 * Database-dependent smoke test for V44 (`V44__revoke_supabase_api_roles.sql`, #547):
 *
 *   - V44 is in `flyway_schema_history` with success and, with or without the Supabase API roles,
 *     PUBLIC executes no app routine and functions the migrator creates later start without PUBLIC
 *     EXECUTE (that part runs outside the API-role guard, so dev and CI match staging). Extension
 *     functions (PostGIS, pg_trgm) keep PUBLIC EXECUTE.
 *   - With the Supabase API roles present and granted everything (the most permissive Supabase
 *     default, as `dev/supabase-parity-init.sql` sets up, plus a column grant), the V44 file leaves them no privilege
 *     on any app table, view, sequence or routine and no default privilege, and tables, sequences
 *     and functions created afterwards start with no grant to them (or PUBLIC EXECUTE).
 *     Judged by `dev/scripts/supabase-api-roles-check.sql`, the same check the CI parity lane
 *     runs and that is run by hand on staging (docs/05). Re-applying the file is clean.
 *   - That check counts effective privileges: a single-column grant, a grant through a role
 *     membership, a grant to PUBLIC and a default privilege for PUBLIC all fail it.
 *   - Run by a non-superuser migrator next to objects another role owns (staging: `postgres` next to
 *     supabase_admin's PostGIS), V44 does not fail on those objects and leaves their grants alone.
 *   - A non-owner role (admin_app's position) still fires the app trigger functions after V44
 *     revoked their PUBLIC EXECUTE: EXECUTE is checked when a trigger is created, not when it fires.
 *
 * Roles and grants are created inside transactions that are rolled back (CREATE ROLE, GRANT and
 * ALTER DEFAULT PRIVILEGES are transactional), so the shared test database is left untouched.
 */
@Tags("database")
class MigrationV44SmokeTest : StringSpec({

    // Schema subject: the migrator (owner), not the suite DB_USER (main_app in CI, #657).
    val dataSource = autoClose(TestDb.migratorPool(maxPoolSize = 4))

    val migrationSql =
        MigrationV44SmokeTest::class.java.classLoader
            .getResourceAsStream("db/migration/V44__revoke_supabase_api_roles.sql")!!
            .bufferedReader()
            .use { it.readText() }

    // Tests run from backend/ktor; the check lives with the other provisioning SQL in dev/scripts.
    val checkSql = File("../../dev/scripts/supabase-api-roles-check.sql").readText()

    data class Posture(
        val relations: Int,
        val relationGrants: Int,
        val routines: Int,
        val routineGrants: Int,
        val defaultAclGrants: Int,
        val newFunctionsPublicExecute: Boolean,
        val ok: Boolean,
    )

    fun posture(conn: Connection): Posture =
        conn.createStatement().use { st ->
            st.executeQuery(checkSql).use { rs ->
                rs.next() shouldBe true
                Posture(
                    relations = rs.getInt("relations"),
                    relationGrants = rs.getInt("relation_grants"),
                    routines = rs.getInt("routines"),
                    routineGrants = rs.getInt("routine_grants"),
                    defaultAclGrants = rs.getInt("default_acl_grants"),
                    newFunctionsPublicExecute = rs.getBoolean("new_functions_public_execute"),
                    ok = rs.getBoolean("ok"),
                )
            }
        }

    fun Connection.exec(vararg sql: String) = createStatement().use { st -> sql.forEach { st.execute(it) } }

    fun Connection.bool(sql: String): Boolean =
        createStatement().use { st ->
            st.executeQuery(sql).use { rs ->
                rs.next()
                rs.getBoolean(1)
            }
        }

    fun inRolledBackTx(block: (Connection) -> Unit) =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                // GRANT ... ON ALL TABLES touches every public table's catalog row: fail fast
                // instead of hanging behind another session's DDL on a shared dev DB.
                conn.exec("SET LOCAL lock_timeout = '5s'")
                block(conn)
            } finally {
                conn.rollback()
                conn.autoCommit = true
            }
        }

    // The Supabase API roles, granted everything on existing objects and by default.
    fun Connection.supabaseApiRolesFullyGranted() =
        exec(
            """
            DO ${'$'}${'$'} BEGIN
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN CREATE ROLE anon NOLOGIN; END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
                    CREATE ROLE authenticated NOLOGIN;
                END IF;
            END ${'$'}${'$'}
            """.trimIndent(),
            "CREATE SEQUENCE public.v44_probe_existing_seq",
            "GRANT ALL ON ALL TABLES IN SCHEMA public TO anon, authenticated",
            "GRANT ALL ON ALL SEQUENCES IN SCHEMA public TO anon, authenticated",
            "GRANT ALL ON ALL ROUTINES IN SCHEMA public TO anon, authenticated",
            "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO anon, authenticated",
            "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON SEQUENCES TO anon, authenticated",
            "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON FUNCTIONS TO anon, authenticated",
            // Undo what V44 already did here at suite start: back to the built-in PUBLIC EXECUTE.
            "GRANT EXECUTE ON ALL ROUTINES IN SCHEMA public TO PUBLIC",
            "ALTER DEFAULT PRIVILEGES GRANT EXECUTE ON FUNCTIONS TO PUBLIC",
        )

    "V44 is applied and, with or without the Supabase API roles, PUBLIC executes no app routine" {
        dataSource.connection.use { conn ->
            conn.bool("SELECT success FROM flyway_schema_history WHERE version = '44'") shouldBe true
            val migrator = "(SELECT relowner FROM pg_class WHERE oid = 'public.flyway_schema_history'::regclass)"
            conn.bool(
                """
                SELECT count(*) > 3
                   AND count(*) FILTER (WHERE has_function_privilege('public', p.oid, 'EXECUTE')) = 0
                  FROM pg_proc p
                 WHERE p.pronamespace = 'public'::regnamespace
                   AND p.proowner = $migrator
                   AND NOT EXISTS (
                           SELECT 1 FROM pg_depend d
                            WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e'
                       )
                """.trimIndent(),
            ) shouldBe true
            // The global default for functions the migrator creates later no longer names PUBLIC.
            conn.bool(
                """
                SELECT EXISTS (
                    SELECT 1 FROM pg_default_acl d
                     WHERE d.defaclrole = $migrator AND d.defaclnamespace = 0 AND d.defaclobjtype = 'f'
                       AND NOT EXISTS (SELECT 1 FROM aclexplode(d.defaclacl) a WHERE a.grantee = 0)
                )
                """.trimIndent(),
            ) shouldBe true
            // Extension members keep their ACLs: the routine loop skips them.
            listOf("st_contains(geometry, geometry)", "similarity(text, text)").forEach { fn ->
                conn.bool("SELECT has_function_privilege('public', '$fn', 'EXECUTE')") shouldBe true
            }
        }
    }

    "with the Supabase API roles granted everything, V44 leaves them no privilege, now or by default" {
        inRolledBackTx { conn ->
            conn.supabaseApiRolesFullyGranted()
            // A column grant lives in attacl, apart from the table ACL: V44's table REVOKE ALL must clear it too.
            conn.exec("GRANT SELECT (id) ON users TO anon")
            val before = posture(conn)
            before.ok shouldBe false
            before.relationGrants shouldBeGreaterThan 0
            before.routineGrants shouldBeGreaterThan 0
            before.defaultAclGrants shouldBeGreaterThan 0
            before.newFunctionsPublicExecute shouldBe true

            conn.exec(migrationSql)

            val after = posture(conn)
            after.relations shouldBeGreaterThan 30
            after.routines shouldBeGreaterThan 3
            after.relationGrants shouldBe 0
            after.routineGrants shouldBe 0
            after.defaultAclGrants shouldBe 0
            after.newFunctionsPublicExecute shouldBe false
            after.ok shouldBe true

            // Objects created after V44 start with no grant to either role (or PUBLIC EXECUTE).
            conn.exec(
                "CREATE TABLE public.v44_probe_tbl (id INT)",
                "CREATE SEQUENCE public.v44_probe_seq",
                "CREATE FUNCTION public.v44_probe_fn() RETURNS INT LANGUAGE SQL AS 'SELECT 1'",
            )
            listOf("anon", "authenticated").forEach { role ->
                val tablePrivileges = "SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER"
                conn.bool("SELECT has_table_privilege('$role', 'public.v44_probe_tbl', '$tablePrivileges')") shouldBe false
                conn.bool("SELECT has_sequence_privilege('$role', 'public.v44_probe_seq', 'USAGE,SELECT,UPDATE')") shouldBe false
                conn.bool("SELECT has_function_privilege('$role', 'public.v44_probe_fn()', 'EXECUTE')") shouldBe false
            }
            posture(conn).ok shouldBe true

            // Re-applying the file is clean (a staging branch-deploy re-apply converges).
            conn.exec(migrationSql)
            posture(conn).ok shouldBe true
        }
    }

    // The check is the gate for CI and staging: it must see every grant PostgREST would honor.
    "the posture check flags a column grant, a role membership, and grants to PUBLIC" {
        inRolledBackTx { conn ->
            conn.supabaseApiRolesFullyGranted()
            conn.exec(migrationSql)
            posture(conn).ok shouldBe true

            conn.exec("GRANT SELECT (id) ON users TO authenticated")
            posture(conn).relationGrants shouldBe 1

            conn.exec(
                "REVOKE SELECT (id) ON users FROM authenticated",
                "CREATE ROLE v44_reader NOLOGIN",
                "GRANT SELECT ON users TO v44_reader",
                "GRANT v44_reader TO anon",
            )
            posture(conn).let {
                it.relationGrants shouldBe 1
                it.ok shouldBe false
            }

            // A grant to PUBLIC reaches both roles.
            conn.exec("REVOKE v44_reader FROM anon", "GRANT SELECT ON users TO PUBLIC")
            posture(conn).relationGrants shouldBe 2

            conn.exec(
                "REVOKE SELECT ON users FROM PUBLIC",
                "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO PUBLIC",
            )
            posture(conn).let {
                it.relationGrants shouldBe 0
                it.defaultAclGrants shouldBe 1
                it.ok shouldBe false
            }
        }
    }

    // Staging's shape: Flyway runs as a non-superuser (`postgres`) while supabase_admin owns PostGIS in
    // public. A schema-wide REVOKE would fail on an object the migrator holds no privilege on.
    "run by a non-superuser migrator, V44 revokes what it owns and leaves other owners' objects alone" {
        inRolledBackTx { conn ->
            conn.supabaseApiRolesFullyGranted()
            conn.exec(
                "CREATE ROLE v44_foreign NOLOGIN",
                "CREATE ROLE v44_migrator NOLOGIN",
                "GRANT CREATE ON SCHEMA public TO v44_foreign, v44_migrator",
                "SET LOCAL ROLE v44_foreign",
                "CREATE TABLE public.v44_foreign_tbl (id INT)",
                "GRANT ALL ON public.v44_foreign_tbl TO anon",
                "SET LOCAL ROLE v44_migrator",
                "CREATE TABLE public.v44_owned_tbl (id INT)",
                "GRANT ALL ON public.v44_owned_tbl TO anon",
                "CREATE FUNCTION public.v44_owned_fn() RETURNS INT LANGUAGE SQL AS 'SELECT 1'",
                "GRANT EXECUTE ON FUNCTION public.v44_owned_fn() TO anon",
                migrationSql,
                "RESET ROLE",
            )
            val tablePrivileges = "SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER"
            conn.bool("SELECT has_table_privilege('anon', 'public.v44_owned_tbl', '$tablePrivileges')") shouldBe false
            conn.bool("SELECT has_function_privilege('anon', 'public.v44_owned_fn()', 'EXECUTE')") shouldBe false
            conn.bool("SELECT has_function_privilege('public', 'public.v44_owned_fn()', 'EXECUTE')") shouldBe false
            // Owned by someone else (v44_foreign; the superuser for users): untouched, and no error above.
            conn.bool("SELECT has_table_privilege('anon', 'public.v44_foreign_tbl', 'SELECT')") shouldBe true
            conn.bool("SELECT has_table_privilege('anon', 'public.users', 'SELECT')") shouldBe true
        }
    }

    "a non-owner role still fires the app trigger functions after V44 revoked their PUBLIC EXECUTE" {
        inRolledBackTx { conn ->
            conn.supabaseApiRolesFullyGranted()
            conn.exec(
                migrationSql,
                "CREATE ROLE v44_trigger_probe NOLOGIN",
                "GRANT SELECT, UPDATE ON reserved_usernames TO v44_trigger_probe",
            )
            conn.bool(
                "SELECT has_function_privilege('v44_trigger_probe', 'reserved_usernames_set_updated_at()', 'EXECUTE')",
            ) shouldBe false

            conn.exec("SET LOCAL ROLE v44_trigger_probe")
            // BEFORE UPDATE triggers reserved_usernames_set_updated_at + _protect_seed both fire:
            // the explicit 2000-01-01 is overwritten with NOW().
            val updatedAt =
                conn.createStatement().use { st ->
                    st.executeQuery(
                        "UPDATE reserved_usernames SET updated_at = '2000-01-01T00:00:00Z' " +
                            "WHERE username = 'admin' RETURNING updated_at",
                    ).use { rs ->
                        rs.next() shouldBe true
                        rs.getObject(1, OffsetDateTime::class.java)
                    }
                }
            updatedAt.year shouldBeGreaterThan 2000
        }
    }
})
