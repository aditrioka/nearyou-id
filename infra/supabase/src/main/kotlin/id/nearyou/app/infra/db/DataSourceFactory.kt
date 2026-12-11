package id.nearyou.app.infra.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.net.URI
import javax.sql.DataSource

data class DbConfig(
    val url: String,
    val user: String,
    val password: String,
    // docs/11 §3.2: small per-instance pools (2-10); maxInstances × poolSize must
    // fit the Supavisor budget. Env-tunable via DB_MAX_POOL_SIZE (application.conf).
    val maxPoolSize: Int = 10,
) {
    // Never print a DbConfig: the generated toString would include the password.
    override fun toString(): String = "DbConfig(url=$url, user=$user, maxPoolSize=$maxPoolSize)"

    companion object {
        /**
         * Parse a libpq connection URI (`postgresql://user:password@host:port/db?params`), the shape
         * of the `admin-app-db-connection-string` secret slot, into a JDBC [DbConfig]. Error
         * messages never echo the input, which carries the password.
         */
        fun fromPostgresUri(
            uri: String,
            maxPoolSize: Int,
        ): DbConfig {
            val parsed = runCatching { URI(uri.trim()) }.getOrNull()
            require(parsed != null && parsed.scheme in setOf("postgresql", "postgres")) {
                "DB connection string is not a postgresql:// URI"
            }
            val userInfo = parsed.userInfo
            require(!userInfo.isNullOrEmpty() && ':' in userInfo && !parsed.host.isNullOrEmpty()) {
                "DB connection string must carry user:password@host"
            }
            val port = if (parsed.port == -1) "" else ":${parsed.port}"
            val query = parsed.rawQuery?.let { "?$it" }.orEmpty()
            return DbConfig(
                // No database path: pgjdbc needs the "/", and the server then defaults the db to the user (as libpq does).
                url = "jdbc:postgresql://${parsed.host}$port${parsed.rawPath.ifEmpty { "/" }}$query",
                user = userInfo.substringBefore(':'),
                password = userInfo.substringAfter(':'),
                maxPoolSize = maxPoolSize,
            )
        }
    }
}

object DataSourceFactory {
    fun create(config: DbConfig): DataSource {
        val hikariConfig =
            HikariConfig().apply {
                jdbcUrl = config.url
                username = config.user
                password = config.password
                maximumPoolSize = config.maxPoolSize
                driverClassName = "org.postgresql.Driver"
                // Defer connectivity check to first checkout; /health/ready is the canonical probe.
                initializationFailTimeout = -1
                // Tight timeout so /health/ready can flip to 503 within its 500 ms budget.
                connectionTimeout = 1_500
                validationTimeout = 500
                // Recycle connections well below pooler idle cutoffs (Supavisor closes
                // idle server connections; Hikari's default 30 min maxLifetime can hand
                // out connections the pooler already dropped). docs/11 §3.2.
                maxLifetime = 300_000
                // Checkout held >10 s without close logs WARN + stack trace — cheap
                // leak detection for the bounded-pool discipline.
                leakDetectionThreshold = 10_000
                // Supavisor transaction mode (:6543) requires server-side prepared
                // statements OFF (docs/11 §3.2; Supabase "connecting to postgres" docs).
                // pgjdbc still prepares client-side; on direct Postgres (dev/CI) this
                // only skips the server-prepare optimization — correctness first.
                addDataSourceProperty("prepareThreshold", "0")
                // Socket-read backstop for black-holed connections: without it a dead-but-
                // ESTABLISHED socket pins its caller (and /health/ready's thread) until the
                // OS gives up. 30 s is far above every legitimate query in the app (probes
                // set their own 2 s statement timeout) while still bounding the failure mode.
                // Startup Flyway runs on this datasource — any future migration expected to
                // hold a single statement >30 s must raise this deliberately.
                addDataSourceProperty("socketTimeout", "30")
            }
        return HikariDataSource(hikariConfig)
    }
}
