package id.nearyou.app.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.hidedistance.HideDistanceRepository
import id.nearyou.app.infra.sentry.CrashReporter
import id.nearyou.app.privateprofile.PrivateProfileRepository
import id.nearyou.app.push.FcmTokenProvider
import id.nearyou.app.push.NotificationContentPreference
import id.nearyou.app.readreceipts.ReadReceiptsRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** One-shot Settings events surfaced as a snackbar then cleared via [SettingsViewModel.onHideDistanceEventShown]. */
enum class HideDistanceEvent {
    /** A non-Premium caller activated the hide-distance toggle → show the Premium upsell. */
    Upsell,

    /** The hide-distance PATCH failed → the toggle reverted; show a non-trapping error. */
    WriteFailed,
}

/** One-shot Settings events for the private-profile toggle, cleared via [SettingsViewModel.onPrivateProfileEventShown]. */
enum class PrivateProfileEvent {
    /** A non-Premium caller activated the private-profile toggle → show the Premium upsell. */
    Upsell,

    /** The private-profile PATCH failed → the toggle reverted; show a non-trapping error. */
    WriteFailed,
}

/**
 * `SettingsRoute`-scoped ViewModel. Owns logout — a best-effort server-side revoke
 * (`POST /api/v1/auth/logout` with the stored refresh token + the device's current FCM token,
 * issued BEFORE the wipe while the Bearer still exists, per the `mobile-settings` logout
 * requirement) followed by an UNCONDITIONAL client wipe (clears [TokenStore] and raises
 * [loggedOut] so the screen routes to sign-in; a failed/offline server call never blocks the
 * wipe). Also owns the Premium privacy toggles: hide-distance (the `hide-distance` capability)
 * and private-profile (the `private-profile` capability), plus the device-local notification
 * chat-preview toggle (mobile-notification-preview-toggle — seeded from
 * [NotificationContentPreference], written back on toggle, no network).
 *
 * On init it seeds each toggle from its repository's `loadState` (`GET /api/v1/user/{hide-distance|private-profile}`):
 * the `*Checked` flow reflects the stored flag ONLY when the caller is effectively Premium, and the
 * `*Premium` flow drives interactive-vs-upsell. Toggling: a non-Premium caller gets an `Upsell` event and
 * NO write; a Premium caller writes optimistically and reverts + emits `WriteFailed` on failure. A null
 * repository (tests that don't wire it) keeps the toggle off / non-Premium and never calls the network.
 *
 * The read-receipts switch (chat-read-receipts) copies that toggle without the Premium gate: it stays disabled
 * ([readReceiptsSeeded] false) until `GET /api/v1/user/read-receipts` succeeds, so it never shows an assumed value.
 */
class SettingsViewModel(
    private val tokenStore: TokenStore,
    private val hideDistance: HideDistanceRepository? = null,
    private val privateProfile: PrivateProfileRepository? = null,
    // logout-revocation: both nullable so tests (and a DI gap) degrade to the previous
    // client-side-only wipe rather than failing resolution. The revoke goes through the AuthFlow
    // repository seam (docs/11 § 2.6 — ViewModels never talk to ApiClients; #542).
    private val authFlow: AuthFlow? = null,
    private val fcmTokenProvider: FcmTokenProvider? = null,
    // mobile-notification-preview-toggle: nullable so tests (and a DI gap) degrade to an inert OFF row.
    private val notificationContentPreference: NotificationContentPreference? = null,
    // premium-entitlement-lifecycle (#490): unbind the RevenueCat identity on logout. Null (tests / DI gap)
    // skips it — the next app-root resume sync then logs RevenueCat out.
    private val premiumEntitlement: PremiumEntitlementSession? = null,
    // mobile-crash-reporting (#492): clear the Sentry user on logout. Null (tests / DI gap) skips it.
    private val crashReporter: CrashReporter? = null,
    // chat-read-receipts: null (tests / DI gap) leaves the row disabled.
    private val readReceipts: ReadReceiptsRepository? = null,
) : ViewModel() {
    private val _loggedOut = MutableStateFlow(false)
    val loggedOut: StateFlow<Boolean> = _loggedOut.asStateFlow()

    private val _hideDistanceChecked = MutableStateFlow(false)
    val hideDistanceChecked: StateFlow<Boolean> = _hideDistanceChecked.asStateFlow()

    private val _hideDistancePremium = MutableStateFlow(false)
    val hideDistancePremium: StateFlow<Boolean> = _hideDistancePremium.asStateFlow()

    private val _hideDistanceEvent = MutableStateFlow<HideDistanceEvent?>(null)
    val hideDistanceEvent: StateFlow<HideDistanceEvent?> = _hideDistanceEvent.asStateFlow()

    private val hideDistanceWriting = MutableStateFlow(false)

    private val _privateProfileChecked = MutableStateFlow(false)
    val privateProfileChecked: StateFlow<Boolean> = _privateProfileChecked.asStateFlow()

    private val _privateProfilePremium = MutableStateFlow(false)
    val privateProfilePremium: StateFlow<Boolean> = _privateProfilePremium.asStateFlow()

    private val _privateProfileEvent = MutableStateFlow<PrivateProfileEvent?>(null)
    val privateProfileEvent: StateFlow<PrivateProfileEvent?> = _privateProfileEvent.asStateFlow()

    private val privateProfileWriting = MutableStateFlow(false)

    private val _chatPreviewChecked = MutableStateFlow(false)
    val chatPreviewChecked: StateFlow<Boolean> = _chatPreviewChecked.asStateFlow()

    private val _readReceiptsChecked = MutableStateFlow(false)
    val readReceiptsChecked: StateFlow<Boolean> = _readReceiptsChecked.asStateFlow()

    private val _readReceiptsSeeded = MutableStateFlow(false)
    val readReceiptsSeeded: StateFlow<Boolean> = _readReceiptsSeeded.asStateFlow()

    private val _readReceiptsWriteFailed = MutableStateFlow(false)
    val readReceiptsWriteFailed: StateFlow<Boolean> = _readReceiptsWriteFailed.asStateFlow()

    private val readReceiptsWriting = MutableStateFlow(false)

    init {
        val contentPreference = notificationContentPreference
        if (contentPreference != null) {
            viewModelScope.launch {
                _chatPreviewChecked.value = contentPreference.previewEnabled()
            }
        }
        val hideRepo = hideDistance
        if (hideRepo != null) {
            viewModelScope.launch {
                hideRepo.loadState()?.let { state ->
                    _hideDistancePremium.value = state.premium
                    // Reflect the stored flag only when effectively Premium; a Free caller (stale TRUE or not)
                    // sees the toggle off + the upsell affordance.
                    _hideDistanceChecked.value = state.premium && state.hideDistance
                }
            }
        }
        val receiptsRepo = readReceipts
        if (receiptsRepo != null) {
            viewModelScope.launch {
                receiptsRepo.load()?.let { stored ->
                    _readReceiptsChecked.value = stored
                    _readReceiptsSeeded.value = true
                }
            }
        }
        val privateRepo = privateProfile
        if (privateRepo != null) {
            viewModelScope.launch {
                privateRepo.loadState()?.let { state ->
                    _privateProfilePremium.value = state.premium
                    _privateProfileChecked.value = state.premium && state.privateProfile
                }
            }
        }
    }

    fun confirmLogout() {
        viewModelScope.launch {
            // Best-effort server-side revoke BEFORE the wipe (the call needs the still-stored
            // Bearer). revokeSession never throws for a network failure; the extra guard covers the token reads.
            try {
                authFlow?.revokeSession(fcmTokenProvider?.currentToken())
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                // Swallowed by contract: logout must complete locally even fully offline.
            } finally {
                // NonCancellable: a VM cleared mid-POST (user backs out of Settings) must still
                // wipe — the server may already have revoked the refresh token.
                withContext(NonCancellable) {
                    tokenStore.clear()
                    // consent-read-reconcile: the Auth plugin would otherwise keep sending the signed-out token.
                    authFlow?.clearCachedBearerTokens()
                    crashReporter?.clearUser()
                    _loggedOut.value = true
                    // After the route flip so the RevenueCat logOut round-trip never delays sign-in routing.
                    premiumEntitlement?.syncIdentity()
                }
            }
        }
    }

    /** Handle a toggle request from the row or its switch. Premium-gated + optimistic with revert-on-failure. */
    fun onHideDistanceToggle(requested: Boolean) {
        val repo = hideDistance
        if (repo == null || !_hideDistancePremium.value) {
            _hideDistanceEvent.value = HideDistanceEvent.Upsell
            return
        }
        if (hideDistanceWriting.value) return
        // Set the in-flight flag SYNCHRONOUSLY (before launch) so a rapid second tap is guarded even
        // when both taps run before the first coroutine body executes — an airtight single-flight defense.
        hideDistanceWriting.value = true
        val previous = _hideDistanceChecked.value
        _hideDistanceChecked.value = requested
        viewModelScope.launch {
            try {
                if (!repo.setHideDistance(requested)) {
                    _hideDistanceChecked.value = previous
                    _hideDistanceEvent.value = HideDistanceEvent.WriteFailed
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } finally {
                hideDistanceWriting.value = false
            }
        }
    }

    fun onHideDistanceEventShown() {
        _hideDistanceEvent.value = null
    }

    /** Handle a private-profile toggle request. Premium-gated + optimistic with revert-on-failure. */
    fun onPrivateProfileToggle(requested: Boolean) {
        val repo = privateProfile
        if (repo == null || !_privateProfilePremium.value) {
            _privateProfileEvent.value = PrivateProfileEvent.Upsell
            return
        }
        if (privateProfileWriting.value) return
        // Set the in-flight flag SYNCHRONOUSLY (before launch) so a rapid second tap is guarded even
        // when both taps run before the first coroutine body executes — an airtight single-flight defense.
        privateProfileWriting.value = true
        val previous = _privateProfileChecked.value
        _privateProfileChecked.value = requested
        viewModelScope.launch {
            try {
                if (!repo.setPrivateProfile(requested)) {
                    _privateProfileChecked.value = previous
                    _privateProfileEvent.value = PrivateProfileEvent.WriteFailed
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } finally {
                privateProfileWriting.value = false
            }
        }
    }

    fun onPrivateProfileEventShown() {
        _privateProfileEvent.value = null
    }

    /** Handle a read-receipts toggle: every tier, ignored until seeded and while a write is in flight; optimistic with revert. */
    fun onReadReceiptsToggle(requested: Boolean) {
        val repo = readReceipts ?: return
        if (!_readReceiptsSeeded.value || readReceiptsWriting.value) return
        readReceiptsWriting.value = true
        val previous = _readReceiptsChecked.value
        _readReceiptsChecked.value = requested
        viewModelScope.launch {
            try {
                if (!repo.set(requested)) {
                    _readReceiptsChecked.value = previous
                    _readReceiptsWriteFailed.value = true
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } finally {
                readReceiptsWriting.value = false
            }
        }
    }

    fun onReadReceiptsErrorShown() {
        _readReceiptsWriteFailed.value = false
    }

    /**
     * Handle the notification chat-preview toggle (mobile-notification-preview-toggle). A device-local
     * write via [NotificationContentPreference] — no Premium gate, no network, no revert path (design D2:
     * a local KV put has no actionable failure). A null preference (tests / DI gap) keeps the row inert.
     */
    fun onChatPreviewToggle(requested: Boolean) {
        val contentPreference = notificationContentPreference ?: return
        _chatPreviewChecked.value = requested
        viewModelScope.launch {
            contentPreference.setPreviewEnabled(requested)
        }
    }
}
