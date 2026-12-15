package id.nearyou.app

import id.nearyou.app.infra.db.DbConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.exception.FlywayValidateException
import java.sql.DriverManager
import java.util.UUID

/**
 * The pre-deploy migrate job's routine, [runMigrations] (database-role-separation § "Migrations run
 * under the migrator credentials, outside the serving process", #657): a re-run is a no-op, a failed
 * connection fails the run, checksum drift fails the run without touching history (also next to a
 * FAILED row), and a FAILED migration, alone or with pending ones, is repaired and retried. Drift and FAILED run two probe migrations
 * (`db/runmigrations-probe`, test resources) in a scratch database on the test server, dropped
 * afterwards, so the shared test database's history is never edited.
 */
@Tags("database")
class RunMigrationsTest : StringSpec({

    val migrator = DbConfig(TestDb.url, TestDb.migratorUser, TestDb.migratorPassword, maxPoolSize = 1)

    fun urlFor(database: String): String {
        val (base, query) = TestDb.url.split('?', limit = 2).let { it[0] to it.getOrNull(1) }
        return base.substringBeforeLast('/') + "/" + database + (query?.let { "?$it" } ?: "")
    }

    fun <T> query(
        url: String,
        sql: String,
        read: (java.sql.ResultSet) -> T,
    ): T =
        DriverManager.getConnection(url, TestDb.migratorUser, TestDb.migratorPassword).use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs ->
                    rs.next()
                    read(rs)
                }
            }
        }

    fun exec(
        url: String,
        sql: String,
    ) = DriverManager.getConnection(url, TestDb.migratorUser, TestDb.migratorPassword).use { conn ->
        conn.createStatement().use { it.execute(sql) }
    }

    "a re-run on a migrated database applies nothing" {
        val count = "SELECT count(*) FROM flyway_schema_history"
        val before = query(TestDb.url, count) { it.getInt(1) }
        runMigrations(migrator)
        query(TestDb.url, count) { it.getInt(1) } shouldBe before
    }

    "a connection that cannot authenticate fails the run" {
        // A role that does not exist fails even under trust authentication.
        shouldThrow<FlywayException> { runMigrations(migrator.copy(user = "no_such_role_657")) }
    }

    "checksum drift fails the run untouched, even next to a FAILED row; a FAILED migration is repaired and retried" {
        check(TestDb.isLocal) { "creates a scratch database: local test servers only" }
        val name = "runmigrations_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val probe = "classpath:db/runmigrations-probe"
        val history = "SELECT count(*) FILTER (WHERE NOT success) || ':' || count(*) FROM flyway_schema_history"
        exec(TestDb.url, "CREATE DATABASE $name")
        try {
            val scratch = migrator.copy(url = urlFor(name))
            runMigrations(scratch, probe)
            query(scratch.url, history) { it.getString(1) } shouldBe "0:2"

            // Drift: an applied migration's checksum no longer matches its file. No repair.
            exec(scratch.url, "UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '1'")
            val checksum = "SELECT checksum FROM flyway_schema_history WHERE version = '1'"
            val drifted = query(scratch.url, checksum) { it.getInt(1) }
            shouldThrow<FlywayValidateException> { runMigrations(scratch, probe) }
            query(scratch.url, checksum) { it.getInt(1) } shouldBe drifted

            // FAILED next to drift: repair() would realign the drift too, so the run fails untouched.
            exec(scratch.url, "UPDATE flyway_schema_history SET success = false WHERE version = '2'")
            shouldThrow<FlywayValidateException> { runMigrations(scratch, probe) }
            query(scratch.url, checksum) { it.getInt(1) } shouldBe drifted
            query(scratch.url, history) { it.getString(1) } shouldBe "1:2"
            exec(scratch.url, "UPDATE flyway_schema_history SET checksum = checksum - 1 WHERE version = '1'")

            // FAILED alone: repaired (the failed row removed), then re-applied.
            runMigrations(scratch, probe)
            query(scratch.url, history) { it.getString(1) } shouldBe "0:2"

            // FAILED next to a pending migration (the deploy that ships the fix): repaired, then both applied.
            exec(scratch.url, "DELETE FROM flyway_schema_history WHERE version = '2'")
            exec(scratch.url, "UPDATE flyway_schema_history SET success = false WHERE version = '1'")
            runMigrations(scratch, probe)
            query(scratch.url, history) { it.getString(1) } shouldBe "0:2"
        } finally {
            exec(TestDb.url, "DROP DATABASE IF EXISTS $name WITH (FORCE)")
        }
    }
})
