package id.nearyou.app.admin.adminaccounts

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport.withOnlyOwners
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * `admin-account-management` races at the repository level (design D7): the sorted
 * `ORDER BY id … FOR NO KEY UPDATE` lock serializes concurrent removals without a deadlock, and
 * the loser gets an in-band outcome, never an exception. Each race releases both calls
 * through a barrier and repeats [RUNS] times. Inside [withOnlyOwners] because the
 * last-owner guard counts owners database-wide.
 */
@Tags("database")
class AdminAccountRepositoryConcurrencyTest : StringSpec({

    val ds: HikariDataSource = AdminAuthTestSupport.hikari()
    val pool = Executors.newFixedThreadPool(2)
    afterSpec {
        pool.shutdownNow()
        ds.close()
    }

    val repo = AdminAccountRepository(ds, AdminAuditLogger(ds), AdminAccountActionRateLimiter(ds))

    val seeded = mutableListOf<UUID>()
    afterEach {
        seeded.forEach { AdminAuthTestSupport.cleanupAdmin(ds, it) }
        seeded.clear()
    }

    fun owner(): UUID = AdminAuthTestSupport.seedAdmin(ds, role = "owner").id.also { seeded += it }

    fun actor(id: UUID) = Actor(id, "127.0.0.1", "race-test")

    /** Run [a] and [b] released together; both outcomes, or the first exception either threw. */
    fun <T> race(
        a: () -> T,
        b: () -> T,
    ): List<T> {
        val barrier = CyclicBarrier(2)
        val futures =
            listOf(a, b).map { call ->
                pool.submit<T> {
                    barrier.await(10, TimeUnit.SECONDS)
                    call()
                }
            }
        return futures.map { it.get(30, TimeUnit.SECONDS) }
    }

    fun restoreOwners(vararg ids: UUID) {
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET role = 'owner', is_active = TRUE WHERE id = ANY (?)").use { ps ->
                ps.setArray(1, conn.createArrayOf("uuid", ids.toList().toTypedArray()))
                ps.executeUpdate()
            }
        }
    }

    fun signInOwners(vararg ids: UUID): Int =
        ids.count { id -> AdminAccountTestSupport.account(ds, id)!!.let { it.isActive && it.role == "owner" } }

    "two last owners stepping down at once leave one owner; the loser gets the last-owner refusal" {
        val o1 = owner()
        val o2 = owner()
        withOnlyOwners(ds, setOf(o1, o2)) {
            repeat(RUNS) { run ->
                restoreOwners(o1, o2)
                val outcomes = race({ repo.changeRole(o1, "admin", actor(o1)) }, { repo.deactivate(o2, actor(o2)) })
                withClue("run $run: $outcomes") {
                    outcomes.map { it::class } shouldContainExactlyInAnyOrder
                        listOf(MutationOutcome.Applied::class, MutationOutcome.LastOwner::class)
                    signInOwners(o1, o2) shouldBe 1
                }
            }
        }
    }

    "two owners demoting each other leave one owner; the loser gets the actor refusal" {
        val o1 = owner()
        val o2 = owner()
        withOnlyOwners(ds, setOf(o1, o2)) {
            repeat(RUNS) { run ->
                restoreOwners(o1, o2)
                val outcomes = race({ repo.changeRole(o2, "admin", actor(o1)) }, { repo.changeRole(o1, "admin", actor(o2)) })
                withClue("run $run: $outcomes") {
                    outcomes.map { it::class } shouldContainExactlyInAnyOrder
                        listOf(MutationOutcome.Applied::class, MutationOutcome.ActorNotOwner::class)
                    signInOwners(o1, o2) shouldBe 1
                }
            }
        }
    }

    "an actor demoted after the route gate cannot write" {
        val o1 = owner()
        val target = AdminAuthTestSupport.seedAdmin(ds, role = "moderator").id.also { seeded += it }
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET role = 'admin' WHERE id = ?").use { ps ->
                ps.setObject(1, o1)
                ps.executeUpdate()
            }
        }
        repo.deactivate(target, actor(o1)) shouldBe MutationOutcome.ActorNotOwner
        repo.changeRole(target, "read_only", actor(o1)) shouldBe MutationOutcome.ActorNotOwner
        repo.reissueEnrollment(target, EnrollmentTokens.mint().hash, actor(o1)) shouldBe ReissueOutcome.ActorNotOwner
        val row = AdminAccountTestSupport.account(ds, target)!!
        row.isActive shouldBe true
        row.role shouldBe "moderator"
        AdminAccountTestSupport.accountActionCount(ds, o1) shouldBe 0
    }

    "two concurrent completions consume the link once" {
        repeat(RUNS) { run ->
            val p = AdminAccountTestSupport.seedPending(ds).also { seeded += it.admin.id }
            val hash = EnrollmentTokens.hashOf(p.token)!!

            fun complete(n: Int) =
                repo.completeEnrollment(
                    accountId = p.admin.id,
                    tokenHash = hash,
                    passwordHash = "placeholder-hash-$n",
                    totpSecretEncrypted = ByteArray(48) { n.toByte() },
                    email = p.admin.email,
                    ip = "127.0.0.1",
                    userAgent = "race-test",
                )
            val outcomes = race({ complete(1) }, { complete(2) })
            withClue("run $run: $outcomes") {
                outcomes.sorted() shouldBe listOf(false, true)
                AdminAccountTestSupport.auditRowsFor(ds, p.admin.id).map { it.actionType } shouldBe listOf("admin_account_enrolled")
            }
        }
    }
})

private const val RUNS = 5
