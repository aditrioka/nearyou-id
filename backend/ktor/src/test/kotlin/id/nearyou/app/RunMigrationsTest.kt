package id.nearyou.app

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.typesafe.config.ConfigFactory
import id.nearyou.app.infra.db.DbConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.exception.FlywayValidateException
import org.slf4j.LoggerFactory
import java.sql.DriverManager
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import ch.qos.logback.classic.Logger as LogbackLogger

/**
 * The pre-deploy migrate job's routine, [runMigrations] (database-role-separation § "Migrations run
 * under the migrator credentials, outside the serving process", #657): a re-run is a no-op, a failed
 * connection fails the run, checksum drift fails the run without touching history (also next to a
 * FAILED row), a migration whose SQL fails fails the run, and a FAILED migration, alone or with
 * pending ones, is repaired and retried. The `migrate` argument of [main] runs it on the `db.*`
 * credentials and returns without serving. Drift and FAILED run two probe migrations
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

    // The event=flyway_validate_failed lines a run logs at ERROR.
    fun validateFailures(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger("id.nearyou.app.Application") as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
        return appender.list
            .filter { it.level == Level.ERROR && it.formattedMessage.startsWith("event=flyway_validate_failed") }
            .map { it.formattedMessage.substringBefore(" message=") }
    }

    // main() reads application.conf; system properties override its db.* keys.
    fun withDbProperties(
        user: String,
        block: () -> Unit,
    ) {
        val props = mapOf("db.url" to TestDb.url, "db.user" to user, "db.password" to TestDb.migratorPassword)
        val previous = props.keys.associateWith { System.getProperty(it) }
        props.forEach { (k, v) -> System.setProperty(k, v) }
        ConfigFactory.invalidateCaches()
        try {
            block()
        } finally {
            previous.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            ConfigFactory.invalidateCaches()
        }
    }

    // A dispatch that fell through to EngineMain would serve and never return: the timeout fails it.
    "the migrate argument migrates on the db.* credentials and returns without serving"
        .config(blockingTest = true, timeout = 2.minutes) {
            val count = "SELECT count(*) FROM flyway_schema_history"
            val before = query(TestDb.url, count) { it.getInt(1) }
            withDbProperties(TestDb.migratorUser) { main(arrayOf("migrate")) }
            query(TestDb.url, count) { it.getInt(1) } shouldBe before
            withDbProperties("no_such_role_657") { shouldThrow<FlywayException> { main(arrayOf("migrate")) } }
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
            validateFailures {
                shouldThrow<FlywayValidateException> { runMigrations(scratch, probe) }
            } shouldBe listOf("event=flyway_validate_failed action=abort")
            query(scratch.url, checksum) { it.getInt(1) } shouldBe drifted

            // FAILED next to drift: repair() would realign the drift too, so the run fails untouched.
            exec(scratch.url, "UPDATE flyway_schema_history SET success = false WHERE version = '2'")
            shouldThrow<FlywayValidateException> { runMigrations(scratch, probe) }
            query(scratch.url, checksum) { it.getInt(1) } shouldBe drifted
            query(scratch.url, history) { it.getString(1) } shouldBe "1:2"
            exec(scratch.url, "UPDATE flyway_schema_history SET checksum = checksum - 1 WHERE version = '1'")

            // FAILED alone: repaired (the failed row removed), then re-applied.
            validateFailures { runMigrations(scratch, probe) } shouldBe
                listOf("event=flyway_validate_failed action=repair_failed_and_retry")
            query(scratch.url, history) { it.getString(1) } shouldBe "0:2"

            // FAILED next to a pending migration (the deploy that ships the fix): repaired, then both applied.
            exec(scratch.url, "DELETE FROM flyway_schema_history WHERE version = '2'")
            exec(scratch.url, "UPDATE flyway_schema_history SET success = false WHERE version = '1'")
            runMigrations(scratch, probe)
            query(scratch.url, history) { it.getString(1) } shouldBe "0:2"

            // A migration whose SQL fails fails the run; nothing more is recorded as applied.
            shouldThrow<FlywayException> { runMigrations(scratch, "$probe,classpath:db/runmigrations-probe-bad") }
            query(scratch.url, "SELECT count(*) FROM flyway_schema_history WHERE success") { it.getInt(1) } shouldBe 2
        } finally {
            exec(TestDb.url, "DROP DATABASE IF EXISTS $name WITH (FORCE)")
        }
    }
})
