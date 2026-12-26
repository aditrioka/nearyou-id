package id.nearyou.app.subscription

import id.nearyou.app.account.emitPrivacyFlipWarning
import id.nearyou.app.account.holdPrivacyWindow
import id.nearyou.app.infra.revenuecatapi.EntitlementAnswer
import id.nearyou.app.infra.revenuecatapi.NoOpReferralEntitlementGranter
import id.nearyou.app.infra.revenuecatapi.PREMIUM_ENTITLEMENT_ID
import id.nearyou.app.infra.revenuecatapi.ReferralEntitlementGranter
import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.data.repository.NotificationDispatcher
import id.nearyou.data.repository.NotificationType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource

/**
 * RevenueCat billing event → subscription-status state machine
 * (`subscription-billing-webhook` capability). Each event is processed in ONE
 * transaction: status apply (read-free `UPDATE users ... RETURNING`, design D6)
 * → idempotency gate (`subscription_events` insert) → notification emit, all
 * committing or rolling back together (design D3).
 *
 * Ordering rationale: the status `UPDATE` runs FIRST (it doubles as the
 * existence/orphan check), then the event insert is the idempotency gate. On a
 * duplicate the whole transaction rolls back, so the status is NOT re-applied
 * and the notification never fires — exactly-once for the user-visible effects.
 *
 * Paid events + promotional grants. A grant (Premium given through the RevenueCat API by the
 * referral-grant-worker or the admin panel) arrives as a `NON_RENEWING_PURCHASE` from the
 * `PROMOTIONAL` store, records a `source = 'referral'` event and activates Premium; unknown
 * event types are benign no-ops that record nothing. An `EXPIRATION` ends Premium only when RevenueCat confirms
 * that no other period is active; it is asked before the transaction. The handler then also schedules the 72h
 * privacy flip for private profiles (idempotent COALESCE) + emits a
 * `privacy_flip_warning` (while a deletion is pending it extends the window
 * instead and stays silent); purchase/renewal clear any pending flip on
 * re-activation — both in the same transaction (privacy-flip-worker capability;
 * the acting `/internal/privacy-flip-worker` applies the flip once the deadline
 * elapses). The time-based grace-elapse downgrade remains deferred to its own
 * worker change.
 */
class SubscriptionService(
    private val dataSource: DataSource,
    private val repository: SubscriptionEventRepository,
    private val notifications: NotificationEmitter,
    private val dispatcher: NotificationDispatcher,
    private val clock: () -> Instant = Instant::now,
    // Pool-bounded JDBC dispatcher (docs/11 §3.2); production passes DbDispatchers.db.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val revenueCat: ReferralEntitlementGranter = NoOpReferralEntitlementGranter,
) {
    /** Domain event built by the route after auth + envelope validation. */
    data class IncomingEvent(
        /** Raw RevenueCat wire type (e.g. `INITIAL_PURCHASE`). */
        val type: String,
        val revenuecatEventId: String,
        val userId: UUID,
        val entitlementStart: Instant?,
        val entitlementEnd: Instant?,
        val amountRupiah: Long?,
        val platform: String?,
    )

    /** All variants map to HTTP 200 — see [RevenueCatWebhookRoutes]. */
    sealed interface Result {
        data object Ok : Result

        data object Duplicate : Result

        /** `app_user_id` matched no user — acknowledged so RevenueCat stops retrying. */
        data object UnknownUser : Result

        /** An unknown event type — recorded nothing. */
        data object Ignored : Result
    }

    /** Throws when an `EXPIRATION` cannot be confirmed or the write fails; the route answers 500 and RevenueCat sends it again. */
    suspend fun process(event: IncomingEvent): Result {
        // Only for an EXPIRATION: the user's events before RevenueCat was asked.
        var eventsWhenAsked: Int? = null
        val transition =
            when (event.type.uppercase()) {
                // Re-activation clears any pending privacy flip (re-subscribe cancels the downgrade).
                "INITIAL_PURCHASE" ->
                    Transition("initial_purchase", STATUS_PREMIUM_ACTIVE, null, EMPTY_BODY, PrivacyFlipAction.CLEAR)
                "RENEWAL" ->
                    Transition("renewal", STATUS_PREMIUM_ACTIVE, null, EMPTY_BODY, PrivacyFlipAction.CLEAR)
                "BILLING_ISSUE" ->
                    Transition(
                        "billing_issue",
                        STATUS_PREMIUM_BILLING_RETRY,
                        NotificationType.SUBSCRIPTION_BILLING_ISSUE,
                        billingIssueBody(),
                        PrivacyFlipAction.NONE,
                    )
                "EXPIRATION" -> {
                    eventsWhenAsked =
                        withContext(dbDispatcher) {
                            dataSource.connection.use { repository.countStatusEvents(it, event.userId) }
                        }
                    if (hasAnotherPeriod(event)) {
                        // Same as a renewal: it also repairs an account that was set to Free too early.
                        Transition("expiration", STATUS_PREMIUM_ACTIVE, null, EMPTY_BODY, PrivacyFlipAction.CLEAR)
                    } else {
                        // Terminal regardless of expiration_reason (docs/01 § Payment Stack). It also
                        // schedules the 72h privacy flip for private profiles (privacy-flip-worker).
                        Transition(
                            "expiration",
                            STATUS_FREE,
                            NotificationType.SUBSCRIPTION_EXPIRED,
                            EMPTY_BODY,
                            PrivacyFlipAction.SCHEDULE_IF_PRIVATE,
                        )
                    }
                }
                // CANCELLATION keeps the user premium until the period ends — no status
                // change, and it neither schedules nor clears a privacy flip.
                "CANCELLATION" -> Transition("cancellation", null, null, EMPTY_BODY, PrivacyFlipAction.NONE)
                // A promotional grant (referral-grant-worker, admin manual grant): RevenueCat reports
                // it as a one-time purchase from the PROMOTIONAL store and has no `GRANT` event. This
                // echo records the source='referral' event and activates Premium. Re-activation
                // clears any pending privacy flip, mirroring INITIAL_PURCHASE/RENEWAL. The app sells
                // no one-time purchase, so one from a real store is ignored.
                "NON_RENEWING_PURCHASE" -> {
                    if (event.platform != STORE_PROMOTIONAL) return ignored(event)
                    Transition(
                        "grant",
                        STATUS_PREMIUM_ACTIVE,
                        null,
                        EMPTY_BODY,
                        PrivacyFlipAction.CLEAR,
                        source = SOURCE_REFERRAL,
                    )
                }
                else -> return ignored(event)
            }

        val emittedIds = mutableListOf<UUID>()
        val result =
            withContext(dbDispatcher) {
                dataSource.connection.use { conn ->
                    conn.autoCommit = false
                    try {
                        val applied =
                            repository.applyStatus(conn, event.userId, transition.newStatus, transition.privacyFlip)
                        if (!applied.exists) {
                            conn.rollback()
                            Result.UnknownUser
                        } else {
                            val isNew =
                                repository.insertEventIfNew(
                                    conn = conn,
                                    userId = event.userId,
                                    eventType = transition.eventType,
                                    source = transition.source,
                                    revenuecatEventId = event.revenuecatEventId,
                                    entitlementStart = event.entitlementStart,
                                    entitlementEnd = event.entitlementEnd,
                                    amountRupiah = event.amountRupiah,
                                    platform = event.platform,
                                )
                            if (!isNew) {
                                // Duplicate: rollback undoes the status apply + flip schedule (so
                                // neither is re-applied) and the notifications below never run.
                                conn.rollback()
                                Result.Duplicate
                            } else {
                                // applyStatus holds the user's row, so no other event can slip in after this count.
                                if (eventsWhenAsked?.let { it + 1 != repository.countStatusEvents(conn, event.userId) } == true) {
                                    unconfirmed(event, "another_event_meanwhile")
                                }
                                transition.notificationType?.let { type ->
                                    notifications.emit(
                                        conn = conn,
                                        recipientId = event.userId,
                                        actorUserId = null,
                                        type = type,
                                        targetType = null,
                                        targetId = null,
                                        bodyData = transition.notificationBody,
                                    )?.let(emittedIds::add)
                                }
                                // A private profile whose grace was just scheduled gets a
                                // privacy_flip_warning carrying the deadline (privacy-flip-worker). While a
                                // deletion is pending the window is extended instead, and that date concerns nobody.
                                if (transition.privacyFlip == PrivacyFlipAction.SCHEDULE_IF_PRIVATE &&
                                    applied.wasPrivate &&
                                    applied.privacyFlipScheduledAt != null &&
                                    !holdPrivacyWindow(conn, event.userId)
                                ) {
                                    notifications.emitPrivacyFlipWarning(conn, event.userId, applied.privacyFlipScheduledAt)
                                        ?.let(emittedIds::add)
                                }
                                conn.commit()
                                Result.Ok
                            }
                        }
                    } catch (t: Throwable) {
                        conn.rollback()
                        throw t
                    } finally {
                        conn.autoCommit = true
                    }
                }
            }

        when (result) {
            Result.Ok ->
                log.info(
                    "event=revenuecat_event_processed type={} user_id={} rc_event_id={}",
                    transition.eventType,
                    event.userId,
                    event.revenuecatEventId,
                )
            Result.Duplicate ->
                log.info("event=revenuecat_event_duplicate user_id={} rc_event_id={}", event.userId, event.revenuecatEventId)
            Result.UnknownUser ->
                log.warn("event=revenuecat_orphan_event user_id={} rc_event_id={}", event.userId, event.revenuecatEventId)
            Result.Ignored -> Unit
        }

        // Post-commit FCM dispatch (fire-and-forget inside the dispatcher impl) so a
        // rolled-back notification is never pushed — mirrors LikeService. A private
        // EXPIRATION dispatches two (subscription_expired + privacy_flip_warning).
        emittedIds.forEach(dispatcher::dispatch)
        return result
    }

    /**
     * RevenueCat sends one `EXPIRATION` per period, and a user can have several at once (a paid plan and a grant,
     * two grants). Only RevenueCat knows whether another one is active: `subscription_events` marks no refund and
     * no revoked grant. Throws when it gives no usable answer, so that the event is sent again.
     */
    private suspend fun hasAnotherPeriod(event: IncomingEvent): Boolean =
        when (val answer = revenueCat.readEntitlement(event.userId.toString(), PREMIUM_ENTITLEMENT_ID)) {
            EntitlementAnswer.Ended -> false
            EntitlementAnswer.NotConfigured -> {
                log.warn("event=revenuecat_not_configured rc_event_id={}", event.revenuecatEventId)
                false
            }
            is EntitlementAnswer.Active -> {
                // RevenueCat updates the customer apart from the event. An answer from before the end names this period.
                // Without a purchase moment there is nothing to compare.
                val endedPeriod = event.entitlementStart?.truncatedTo(ChronoUnit.SECONDS)
                if (endedPeriod == null || answer.purchasedAt == endedPeriod) {
                    unconfirmed(event, "ended_period_still_active")
                }
                log.info("event=revenuecat_premium_continues user_id={} rc_event_id={}", event.userId, event.revenuecatEventId)
                true
            }
            is EntitlementAnswer.Failed -> unconfirmed(event, answer.reason)
        }

    private fun unconfirmed(
        event: IncomingEvent,
        reason: String,
    ): Nothing {
        // No user id: error lines go to Sentry (backend-error-reporting).
        log.error("event=revenuecat_premium_unconfirmed rc_event_id={} reason={}", event.revenuecatEventId, reason)
        error("RevenueCat did not confirm that Premium ended")
    }

    private fun ignored(event: IncomingEvent): Result {
        log.info("event=revenuecat_event_ignored type={} user_id={}", event.type, event.userId)
        return Result.Ignored
    }

    private fun billingIssueBody(): JsonObject =
        buildJsonObject {
            put("grace_end_at", JsonPrimitive(clock().plus(Duration.ofDays(GRACE_DAYS)).toString()))
        }

    private data class Transition(
        val eventType: String,
        val newStatus: String?,
        val notificationType: NotificationType?,
        val notificationBody: JsonObject,
        val privacyFlip: PrivacyFlipAction,
        val source: String = SOURCE_PAID,
    )

    private companion object {
        const val STATUS_PREMIUM_ACTIVE = "premium_active"
        const val STATUS_PREMIUM_BILLING_RETRY = "premium_billing_retry"
        const val STATUS_FREE = "free"
        const val SOURCE_PAID = "paid"
        const val SOURCE_REFERRAL = "referral"

        /** RevenueCat's `store` value `PROMOTIONAL`, lowercased by the route. */
        const val STORE_PROMOTIONAL = "promotional"
        const val GRACE_DAYS = 7L
        val EMPTY_BODY: JsonObject = buildJsonObject {}
        val log = LoggerFactory.getLogger(SubscriptionService::class.java)
    }
}
