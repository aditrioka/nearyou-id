package id.nearyou.app.admin.adminaccounts

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.adminaccounts.AdminAccountTestSupport.withOnlyOwners
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.auth.SessionRepository
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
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

    /** [id] acting through a fresh live session. */
    fun actor(id: UUID): Actor {
        val session = AdminAuthTestSupport.sessionByTokenHash(ds, AdminAuthTestSupport.seedSession(ds, id))!!.id
        return Actor(id, session, "127.0.0.1", "race-test")
    }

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
                val (by1, by2) = listOf(actor(o1), actor(o2))
                val outcomes = race({ repo.changeRole(o1, "admin", by1) }, { repo.deactivate(o2, by2) })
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
                val (by1, by2) = listOf(actor(o1), actor(o2))
                val outcomes = race({ repo.changeRole(o2, "admin", by1) }, { repo.changeRole(o1, "admin", by2) })
                withClue("run $run: $outcomes") {
                    outcomes.map { it::class } shouldContainExactlyInAnyOrder
                        listOf(MutationOutcome.Applied::class, MutationOutcome.ActorNotOwner::class)
                    signInOwners(o1, o2) shouldBe 1
                }
            }
        }
    }

    fun reset(
        target: UUID,
        by: Actor,
    ) = repo.resetSignIn(target, "placeholder", EnrollmentTokens.mint().hash, by)

    "two owners resetting each other apply one reset; the other owner can still sign in" {
        repeat(RUNS) { run ->
            val o1 = owner()
            val o2 = owner()
            val (by1, by2) = listOf(actor(o1), actor(o2))
            val outcomes = race({ reset(o2, by = by1) }, { reset(o1, by = by2) })
            withClue("run $run: $outcomes") {
                outcomes.map { it::class } shouldContainExactlyInAnyOrder
                    listOf(MutationOutcome.Applied::class, MutationOutcome.ActorNotOwner::class)
                listOf(o1, o2).count { AdminAccountTestSupport.account(ds, it)!!.totpSecretEncrypted != null } shouldBe 1
            }
        }
    }

    "the last active owner cannot be reset" {
        val last = owner()
        val cookie = AdminAuthTestSupport.seedSession(ds, last)
        withOnlyOwners(ds, setOf(last)) { reset(last, by = actor(last)) shouldBe MutationOutcome.LastOwner }
        AdminAccountTestSupport.account(ds, last)!!.totpSecretEncrypted.shouldNotBeNull()
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldBeNull()
        AdminAccountTestSupport.accountActionCount(ds, last) shouldBe 0
    }

    /** Every owner write by [actor] is refused under the lock and changes nothing. */
    fun assertCannotWrite(actor: Actor) {
        val target = AdminAuthTestSupport.seedAdmin(ds, role = "moderator").id.also { seeded += it }
        val cookie = AdminAuthTestSupport.seedSession(ds, target)
        val gone = AdminAuthTestSupport.seedAdmin(ds, role = "moderator", isActive = false).id.also { seeded += it }
        val email = "stale+${UUID.randomUUID().toString().take(8)}@nearyou.id"
        repo.create(email, "Stale", "moderator", "placeholder", EnrollmentTokens.mint().hash, actor) shouldBe
            CreateOutcome.ActorNotOwner
        repo.deactivate(target, actor) shouldBe MutationOutcome.ActorNotOwner
        repo.reactivate(gone, actor) shouldBe MutationOutcome.ActorNotOwner
        repo.changeRole(target, "read_only", actor) shouldBe MutationOutcome.ActorNotOwner
        repo.signOutEverywhere(target, actor) shouldBe MutationOutcome.ActorNotOwner
        repo.reissueEnrollment(target, EnrollmentTokens.mint().hash, actor) shouldBe MutationOutcome.ActorNotOwner
        repo.resetSignIn(target, "placeholder", EnrollmentTokens.mint().hash, actor) shouldBe MutationOutcome.ActorNotOwner
        AdminAccountTestSupport.idByEmail(ds, email).shouldBeNull()
        with(AdminAccountTestSupport.account(ds, target)!!) {
            isActive shouldBe true
            role shouldBe "moderator"
            totpSecretEncrypted.shouldNotBeNull()
        }
        AdminAccountTestSupport.account(ds, gone)!!.isActive shouldBe false
        AdminAccountTestSupport.revokedAt(ds, cookie).shouldBeNull()
        AdminAccountTestSupport.accountActionCount(ds, actor.id) shouldBe 0
    }

    fun setOwnerColumn(
        id: UUID,
        assignment: String,
    ) {
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE admin_users SET $assignment WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeUpdate()
            }
        }
    }

    "an actor demoted after the route gate cannot write" {
        val o1 = owner()
        setOwnerColumn(o1, "role = 'admin'")
        assertCannotWrite(actor(o1))
    }

    "an actor deactivated after the route gate cannot write" {
        val o1 = owner()
        setOwnerColumn(o1, "is_active = FALSE")
        assertCannotWrite(actor(o1))
    }

    "an actor whose session was revoked after the route gate cannot write" {
        val actor = actor(owner())
        SessionRepository(ds).revoke(actor.sessionId)
        assertCannotWrite(actor)
    }

    "an expired link cannot be completed even after the route's own check passed" {
        // The route checks the link before the credential-gate wait and the Argon2id hash;
        // only the UPDATE's `enrollment_expires_at > NOW()` closes that window.
        val p = AdminAccountTestSupport.seedPending(ds, expiresIn = Duration.ofMinutes(-1)).also { seeded += it.admin.id }
        repo.completeEnrollment(
            accountId = p.admin.id,
            tokenHash = EnrollmentTokens.hashOf(p.token)!!,
            passwordHash = "placeholder-hash",
            totpSecretEncrypted = ByteArray(48),
            email = p.admin.email,
            ip = "127.0.0.1",
            userAgent = "race-test",
        ) shouldBe false
        AdminAccountTestSupport.account(ds, p.admin.id)!!.totpSecretEncrypted.shouldBeNull()
        AdminAccountTestSupport.auditRowsFor(ds, p.admin.id).shouldBeEmpty()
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

// Each run writes one audit row for the winner; past 10 runs the 10/h account-action cap
// would refuse the race as RateLimited, so keep RUNS at or below 10.
private const val RUNS = 5
