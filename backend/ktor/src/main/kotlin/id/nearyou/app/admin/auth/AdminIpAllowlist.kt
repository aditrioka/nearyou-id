package id.nearyou.app.admin.auth

import id.nearyou.app.admin.SuspensionUnbanWorker
import id.nearyou.app.common.clientIp
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.RouteScopedPlugin
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.CallSetup
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.sql.Connection
import javax.sql.DataSource

/**
 * The admin IP allowlist (`admin-ip-allowlist`): while on, every request made with the admin
 * panel's credentials is answered 403 from a client address outside the configured ranges. That is
 * the whole `/admin` subtree ([adminIpAllowlistGuard]) and the admin-session path of the CSAM
 * webhook, which is mounted outside it and calls [admits] itself.
 *
 * Configured by the `admin-ip-allowlist` Secret Manager slot, read once at startup: `off`
 * (the default), or comma-separated IPv4/IPv6 addresses and CIDR ranges. It is never edited
 * from the panel, which would put the editor behind the lock it controls.
 *
 * Operator runbook (turn on, break-glass, who changed it): `docs/07-Operations.md`
 * § Secret Management Runbook → Admin IP allowlist.
 */
class AdminIpAllowlist private constructor(
    val enabled: Boolean,
    private val ranges: List<IpRange>,
    /** 1-based positions of the skipped entries; never their text, which could be a mis-pasted credential. */
    private val invalidPositions: List<Int>,
) {
    /** A [clientIp] that is not an IP literal (the extractor's `unknown`) matches nothing. */
    fun allows(clientIp: String): Boolean {
        if (!enabled) return true
        val address = addressBytes(clientIp) ?: return false
        return ranges.any { it.contains(address) }
    }

    /** [allows] for a live request. A refusal is logged; the caller answers the 403. */
    internal fun admits(call: ApplicationCall): Boolean {
        if (allows(call.clientIp)) return true
        // Never the path: /admin/enroll/{token} carries a live credential.
        log.warn("event=admin_ip_allowlist_denied client_ip={}", call.clientIp)
        return false
    }

    /** What the audit row stores. Canonical and sorted, so reordering the slot's entries is not a change. */
    internal val auditState: JsonObject =
        buildJsonObject {
            put("enabled", enabled)
            if (enabled) {
                put("ranges", JsonArray(ranges.map { it.toString() }.distinct().sorted().map(::JsonPrimitive)))
                if (invalidPositions.isNotEmpty()) put("invalid_entries", invalidPositions.size)
            }
        }

    companion object {
        val OFF = AdminIpAllowlist(enabled = false, ranges = emptyList(), invalidPositions = emptyList())

        /**
         * Parses the slot value and logs the resulting state. A malformed entry is skipped, not
         * fatal: Cloud Run resolves the slot at every cold start, so failing boot would take the
         * whole API down. When entries exist but none is valid, the allowlist is ON and denies
         * everyone, because a mistyped restriction must not silently leave the panel open.
         */
        fun load(
            raw: String?,
            environment: String,
        ): AdminIpAllowlist {
            val allowlist = parse(raw.orEmpty())
            for (position in allowlist.invalidPositions) {
                log.error("event=admin_ip_allowlist_invalid_entry slot=admin-ip-allowlist position={}", position)
            }
            when {
                allowlist.enabled ->
                    log.info(
                        "event=admin_ip_allowlist state=on ranges={} invalid_entries={}",
                        allowlist.ranges.size,
                        allowlist.invalidPositions.size,
                    )
                // The deploy binds the slot there, so a missing value means a lost binding: if the
                // allowlist had been on, the panel would have reopened without anyone asking.
                raw.isNullOrBlank() && (environment == "staging" || environment == "production") ->
                    log.error("event=admin_ip_allowlist state=off reason=unset slot=admin-ip-allowlist")
                else -> log.info("event=admin_ip_allowlist state=off")
            }
            return allowlist
        }

        private fun parse(raw: String): AdminIpAllowlist {
            val entries = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (entries.isEmpty() || raw.trim().equals("off", ignoreCase = true)) return OFF
            val parsed = entries.map(IpRange::parse)
            return AdminIpAllowlist(
                enabled = true,
                ranges = parsed.filterNotNull(),
                invalidPositions = parsed.indices.filter { parsed[it] == null }.map { it + 1 },
            )
        }
    }
}

/**
 * 403s every request under the route it is installed on whose `call.clientIp` is not allowed,
 * before the session gate, the login throttle and every handler (`CallSetup` runs first).
 */
internal fun adminIpAllowlistGuard(allowlist: AdminIpAllowlist): RouteScopedPlugin<Unit> =
    createRouteScopedPlugin("AdminIpAllowlistGuard") {
        on(CallSetup) { call ->
            if (allowlist.admits(call)) return@on
            // Cloudflare caches /admin/static/* by extension; a cached 403 would reach allowed admins.
            call.response.header(HttpHeaders.CacheControl, AdminAuthProvider.NO_STORE)
            call.respondText(DENIED_BODY, ContentType.Text.Plain, HttpStatusCode.Forbidden)
        }
    }

/**
 * Records the active state in `admin_actions_log` as the system actor when it differs from the
 * last recorded one (no row = off). The process cannot see a slot edit, only the value it starts
 * with, so this runs at every startup. Fail-soft after [AUDIT_ATTEMPTS] tries: the next start
 * tries again, but a list that is changed back before then leaves no row.
 *
 * [revision] is Cloud Run's `K_REVISION`. Two live revisions with different lists each record
 * their own state, so rows can alternate; the revision in `reason` tells them apart.
 */
internal fun recordAdminIpAllowlistChange(
    dataSource: DataSource,
    allowlist: AdminIpAllowlist,
    revision: String?,
) {
    // ponytail: no delay between tries. They cover a slow first connection of the pool, and the pool
    // already waits out its own connection timeout each time.
    repeat(AUDIT_ATTEMPTS) { attempt ->
        try {
            dataSource.connection.use { conn ->
                conn.autoCommit = false
                try {
                    recordChange(conn, allowlist.auditState, revision)
                    conn.commit()
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                }
            }
            return
        } catch (e: Exception) {
            // The class only: a Postgres error detail can quote the row, i.e. the operator's ranges.
            if (attempt == AUDIT_ATTEMPTS - 1) log.error("event=admin_ip_allowlist_audit_failed reason={}", e.javaClass.simpleName)
        }
    }
}

private fun recordChange(
    conn: Connection,
    active: JsonObject,
    revision: String?,
) {
    // Serialises instances that start together. A separate statement from the read below, so
    // the read's snapshot is taken after the lock is held.
    conn.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($ALLOWLIST_AUDIT_LOCK_KEY)") }
    val recorded =
        conn.prepareStatement(
            "SELECT after_state::text FROM admin_actions_log WHERE action_type = ? ORDER BY created_at DESC LIMIT 1",
        ).use { ps ->
            ps.setString(1, ACTION_TYPE)
            ps.executeQuery().use { rs -> if (rs.next()) Json.parseToJsonElement(rs.getString(1)) else AdminIpAllowlist.OFF.auditState }
        }
    if (recorded == active) return
    // clock_timestamp(), not the column's NOW() default: NOW() is the transaction start, which
    // can precede the wait for the lock and would put rows out of order.
    conn.prepareStatement(
        """
        INSERT INTO admin_actions_log (admin_id, action_type, reason, before_state, after_state, created_at)
        VALUES (?, ?, ?, ?::jsonb, ?::jsonb, clock_timestamp())
        """.trimIndent(),
    ).use { ps ->
        ps.setObject(1, SuspensionUnbanWorker.SYSTEM_ACTOR_ID)
        ps.setString(2, ACTION_TYPE)
        ps.setString(3, revision?.let { "revision=$it" })
        ps.setString(4, recorded.toString())
        ps.setString(5, active.toString())
        ps.executeUpdate()
    }
}

/** An address range, held as its network address with the host bits cleared. */
internal class IpRange private constructor(
    private val network: ByteArray,
    private val prefix: Int,
) {
    /** False across address families: an IPv4 address is 4 bytes, an IPv6 one 16. */
    fun contains(address: ByteArray): Boolean = address.size == network.size && address.masked(prefix).contentEquals(network)

    override fun toString(): String = "${InetAddress.getByAddress(network).hostAddress}/$prefix"

    companion object {
        // Digits only: String.toInt() also accepts "-0" and "+24", and "/-0" would open a whole family.
        private val PREFIX = Regex("[0-9]{1,3}")

        fun parse(entry: String): IpRange? {
            val literal = entry.substringBefore('/')
            val bytes = addressBytes(literal) ?: return null
            // The JDK turns an IPv4-mapped literal into 4 bytes, so its prefix no longer means what was written.
            if (':' in literal && bytes.size == IPV4_BYTES) return null
            val maxPrefix = bytes.size * Byte.SIZE_BITS
            val prefix =
                if ('/' in entry) {
                    entry.substringAfter('/').takeIf(PREFIX::matches)?.toInt() ?: return null
                } else {
                    maxPrefix
                }
            return if (prefix <= maxPrefix) IpRange(bytes.masked(prefix), prefix) else null
        }
    }
}

/** Null unless [literal] is an IP literal, so `getByName` never does a DNS lookup. An IPv4-mapped one gives 4 bytes. */
private fun addressBytes(literal: String): ByteArray? =
    literal.takeIf(InetSanitizer::isInetLiteral)?.let { runCatching { InetAddress.getByName(it).address }.getOrNull() }

/** Clears every bit after the first [prefix]. */
private fun ByteArray.masked(prefix: Int): ByteArray =
    ByteArray(size) { i ->
        val keptBits = (prefix - i * Byte.SIZE_BITS).coerceIn(0, Byte.SIZE_BITS)
        (this[i].toInt() and (0xFF shl (Byte.SIZE_BITS - keptBits))).toByte()
    }

private const val IPV4_BYTES = 4
private const val AUDIT_ATTEMPTS = 3
private const val ACTION_TYPE = "admin_ip_allowlist_changed"
private const val DENIED_BODY = "Access to the admin panel is restricted to approved networks."

/** ASCII "adminIP". Outside the 32-bit range, so it cannot meet the `hashtext` keys other features lock on. */
internal const val ALLOWLIST_AUDIT_LOCK_KEY = 0x61646D696E4950L

private val log = LoggerFactory.getLogger("id.nearyou.app.admin.auth.AdminIpAllowlist")
