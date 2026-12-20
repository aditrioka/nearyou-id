package id.nearyou.app.account

import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.data.repository.NotificationDispatcher
import java.time.Instant
import java.util.UUID

/**
 * Thin orchestration layer for the user-initiated account-deletion lifecycle
 * (docs/11 §3.1 Routes → Service → Repository; design D3). The idempotency and
 * cancel guards are enforced atomically in SQL by [AccountDeletionRepository]. This
 * layer adds the warning a restore owes a person whose 72-hour privacy window starts again.
 */
class AccountDeletionService(
    private val repository: AccountDeletionRepository,
    private val notifications: NotificationEmitter,
    private val dispatcher: NotificationDispatcher,
) {
    /** Idempotently schedule deletion with a 30-day grace; returns the hard-delete deadline. */
    suspend fun requestDeletion(userId: UUID): Instant = repository.requestDeletion(userId)

    /** Cancel/restore within grace; `true` if a pending request was cancelled, `false` if there was nothing to cancel. */
    suspend fun cancelDeletion(userId: UUID): Boolean {
        var warning: UUID? = null
        val cancelled =
            repository.cancelDeletion(userId) { conn, windowEnds ->
                warning = notifications.emitPrivacyFlipWarning(conn, userId, windowEnds)
            }
        // After the commit, so a rolled-back warning is never pushed.
        warning?.let(dispatcher::dispatch)
        return cancelled
    }

    /** The caller's pending hard-delete deadline, or `null` when none is scheduled. */
    suspend fun getStatus(userId: UUID): Instant? = repository.getStatus(userId)
}
