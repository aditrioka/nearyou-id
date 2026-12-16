package id.nearyou.app

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.DriverManager

/**
 * The test database's two roles (#657, database-role-separation).
 *
 * - [user] / [password] (`DB_USER` / `DB_PASSWORD`): what every suite connects as. CI sets
 *   `DB_USER=main_app`, so the code under test runs with the runtime role's privileges.
 *   Locally it defaults to `postgres`, as before.
 * - [migratorUser] / [migratorPassword] (`DB_MIGRATOR_USER` / `DB_MIGRATOR_PASSWORD`, password
 *   falling back to `DB_PASSWORD`): the owner that runs Flyway. Only suites whose subject is the
 *   schema or the owner use it: migration smoke tests, realtime RLS run as `authenticated`,
 *   test-role provisioning, owner-only DDL/EXPLAIN checks and the audit-log cleanup bypass.
 */
object TestDb {
    const val MAIN_APP = "main_app"

    val url: String = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"
    val user: String = System.getenv("DB_USER") ?: "postgres"
    val password: String = System.getenv("DB_PASSWORD") ?: "postgres"
    val migratorUser: String = System.getenv("DB_MIGRATOR_USER") ?: "postgres"
    val migratorPassword: String = System.getenv("DB_MIGRATOR_PASSWORD") ?: password

    /** True for a local test database: the only kind the role provisioning below may touch. */
    val isLocal: Boolean = Regex("""^jdbc:postgresql://(localhost|127\.0\.0\.1)[:/]""").containsMatchIn(url)

    fun migratorConnection(): Connection = DriverManager.getConnection(url, migratorUser, migratorPassword)

    /** A small migrator pool; close it with the spec (`autoClose`). */
    fun migratorPool(maxPoolSize: Int = 2): HikariDataSource = pool(migratorUser, migratorPassword, maxPoolSize)

    /** A small pool as [user], the role the code under test runs as; close it with the spec. */
    fun runtimePool(maxPoolSize: Int = 2): HikariDataSource = pool(user, password, maxPoolSize)

    private fun pool(
        poolUser: String,
        poolPassword: String,
        maxPoolSize: Int,
    ): HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = url
                username = poolUser
                password = poolPassword
                maximumPoolSize = maxPoolSize
                minimumIdle = 0
                initializationFailTimeout = -1
            },
        )

    /**
     * Give the V47 `main_app` role (created NOLOGIN by the migration) LOGIN with the test
     * password, as the provisioning script does from Secret Manager on staging. The test password
     * is [password], the same convention as `AdminAppRole`; local databases only, so an exported
     * staging `DB_URL` can never reset the deployed role.
     */
    fun ensureMainAppLogin() {
        check(isLocal) { "TestDb only provisions main_app on a local test database (DB_URL host must be localhost)" }
        val quoted = "'" + password.replace("'", "''") + "'"
        migratorConnection().use { conn ->
            conn.createStatement().use { it.execute("ALTER ROLE $MAIN_APP WITH LOGIN PASSWORD $quoted") }
        }
    }

    fun mainAppConnection(): Connection = DriverManager.getConnection(url, MAIN_APP, password)
}
