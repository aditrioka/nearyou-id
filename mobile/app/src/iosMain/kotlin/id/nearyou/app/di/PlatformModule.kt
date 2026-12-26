package id.nearyou.app.di

import id.nearyou.app.auth.GoogleSignInClient
import id.nearyou.app.auth.GoogleSignInGateway
import id.nearyou.app.auth.SecureTokenStore
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.data.consent.DurableConsentSnapshotStore
import id.nearyou.app.data.guest.GuestTokenStore
import id.nearyou.app.data.guest.IosGuestTokenStore
import id.nearyou.app.data.onboarding.IosOnboardingStore
import id.nearyou.app.data.onboarding.OnboardingStore
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.IosImagePicker
import id.nearyou.app.infra.admob.AdProvider
import id.nearyou.app.infra.admob.IosAdProvider
import id.nearyou.app.location.IosLocationPermissionController
import id.nearyou.app.location.IosLocationProvider
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.notifications.IosNotificationPermissionController
import id.nearyou.app.notifications.IosNotificationPromptOneShot
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPromptOneShot
import id.nearyou.app.push.FcmTokenProvider
import id.nearyou.app.push.IosFcmTokenProvider
import id.nearyou.app.push.IosNotificationContentPreferenceStore
import id.nearyou.app.push.NotificationContentPreference
import id.nearyou.app.push.PersistedNotificationContentPreference
import id.nearyou.app.share.IosTextSharer
import id.nearyou.app.share.TextSharer
import id.nearyou.app.timeline.LocationProvider
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

actual val platformModule: Module =
    module {
        single<TokenStore> { SecureTokenStore() }
        // mobile-amplitude-analytics — the durable consent snapshot (resolves #198). NSUserDefaults
        // (non-secret consent flags; synchronous to match the ConsentSnapshotStore interface).
        single<ConsentSnapshotStore> { DurableConsentSnapshotStore() }
        // guest-global-browse: the anonymous guest token (non-secret, reused across restarts).
        single<GuestTokenStore> { IosGuestTokenStore() }
        // mobile-onboarding: the username of a new account that has not finished onboarding.
        single<OnboardingStore> { IosOnboardingStore() }
        single<GoogleSignInGateway> { GoogleSignInClient() }
        // mobile-location-permission-flow — the real CLLocationManager-backed provider replaces the
        // StubLocationProvider as the production binding; the controller drives when-in-use authorization.
        // mobile-location-acquisition-tuning — bound behind a qualifier; the unqualified LocationProvider
        // consumers inject is the CachingLocationProvider decorator (mobileModule) wrapping this.
        single<LocationProvider>(named("deviceLocation")) { IosLocationProvider() }
        single<LocationPermissionController> { IosLocationPermissionController() }
        // mobile-chat-screen (task 9.4) — UNUserNotificationCenter-backed permission controller.
        single<NotificationPermissionController> { IosNotificationPermissionController() }
        // The first-send rationale one-shot, persisted once per install (#494).
        single<NotificationPromptOneShot> { IosNotificationPromptOneShot() }
        // mobile-fcm-token-registration — the iOS FCM token provider (Firebase Messaging Pod). The
        // vendor SDK import is confined to this actual (FcmPushSourceGuardTest enforces the boundary).
        single<FcmTokenProvider> { IosFcmTokenProvider(get()) }
        // mobile-push-message-handling — the content-privacy preference (default OFF); persisted into the
        // group.id.nearyou.shared App-Group suite so the out-of-process NSE can read it (design D4).
        single<NotificationContentPreference> {
            PersistedNotificationContentPreference(IosNotificationContentPreferenceStore())
        }
        // image-attached-posts (Phase 4) — the iOS PHPickerViewController actual (presented from the
        // key-window top view controller). The picker needs NO Photo Library permission; the actual
        // downscales + re-encodes the picked image to ≤5 MB JPEG (IosImageCompressor).
        single<ImagePicker> { IosImagePicker() }
        // mobile-referral: the phone's own share menu, presented from the top view controller.
        single<TextSharer> { IosTextSharer() }
        // mobile-admob-ads-foundation — the iOS Google Mobile Ads + UMP AdProvider actual over the
        // :infra:admob cocoapods cinterop (vendor SDKs fenced there, invariant #16). The UMP form + ad
        // loader present from the key-window top view controller (no Context needed).
        single<AdProvider> { IosAdProvider() }
    }
