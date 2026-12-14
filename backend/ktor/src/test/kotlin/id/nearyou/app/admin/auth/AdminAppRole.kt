package id.nearyou.app.admin.auth

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.TestDb
import java.io.File
import java.sql.Connection
import java.util.concurrent.atomic.AtomicLong
import javax.sql.DataSource

/**
 * The scoped `admin_app` Postgres role on the test database, provisioned from the SAME
 * `dev/scripts/admin-app-grants.sql` the staging/production provisioning applies (#546).
 * [AdminAuthTestSupport.withAdminApp] runs `admin(...)` through [dataSource], so every admin
 * route suite fails if the admin module touches a table the grants file does not cover.
 */
object AdminAppRole {
    const val ROLE = "admin_app"

    // The test DB superuser's own password: no extra credential lives in this repo, and
    // parallel test JVMs on one dev DB set the same value instead of resetting each other.
    private val testPassword = System.getenv("DB_PASSWORD") ?: "postgres"

    /** Connections the admin module has drawn from [dataSource]; proves `withAdminApp` defaults to it. */
    val connectionsServed = AtomicLong()

    private val jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5433/nearyou_dev"

    /** One small shared pool per test JVM; process exit closes it. */
    val dataSource: DataSource by lazy {
        // This resets the role's password and grants: refuse anything but a local test DB,
        // so an exported staging DB_URL can never rewrite the deployed admin_app role.
        check(Regex("""^jdbc:postgresql://(localhost|127\.0\.0\.1)[:/]""").containsMatchIn(jdbcUrl)) {
            "AdminAppRole only provisions a local test database (DB_URL host must be localhost)"
        }
        val quotedPassword = "'" + testPassword.replace("'", "''") + "'"
        // Role DDL and GRANTs need the owner: provision on a migrator connection (#657).
        TestDb.migratorConnection().use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    DO ${'$'}${'$'} BEGIN
                        CREATE ROLE $ROLE LOGIN PASSWORD $quotedPassword;
                    EXCEPTION WHEN duplicate_object OR unique_violation THEN
                        ALTER ROLE $ROLE WITH LOGIN PASSWORD $quotedPassword;
                    END ${'$'}${'$'}
                    """.trimIndent(),
                )
                st.execute(grantsSql())
            }
        }
        val pool =
            HikariDataSource(
                HikariConfig().apply {
                    jdbcUrl = this@AdminAppRole.jdbcUrl
                    username = ROLE
                    password = testPassword
                    // docs/11 §3.2 test-pool size; idles to zero between suites (CI connection budget, #157).
                    maximumPoolSize = 2
                    minimumIdle = 0
                    idleTimeout = 10_000
                    initializationFailTimeout = -1
                },
            )
        object : DataSource by pool {
            override fun getConnection(): Connection = pool.connection.also { connectionsServed.incrementAndGet() }
        }
    }

    private fun grantsSql(): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return File(checkNotNull(dir) { "repo root (settings.gradle.kts) not found" }, "dev/scripts/admin-app-grants.sql")
            .readText()
    }
}

/**
 * Test-cleanup escape hatch for the V43 `admin_actions_log` immutability trigger: run [block] on
 * a fresh migrator (owner) connection with `session_replication_role = replica`, which skips
 * ordinary triggers for that session only. Neither `main_app` nor `admin_app` may set it or
 * DELETE from the log (#657), so the bypass never runs on a suite's own connection. Restored in
 * `finally` before the connection closes.
 */
fun <T> withAuditLogImmutabilityBypassed(block: (owner: Connection) -> T): T =
    TestDb.migratorConnection().use { owner ->
        owner.createStatement().use { it.execute("SET session_replication_role = replica") }
        try {
            block(owner)
        } finally {
            owner.createStatement().use { it.execute("SET session_replication_role = DEFAULT") }
        }
    }
