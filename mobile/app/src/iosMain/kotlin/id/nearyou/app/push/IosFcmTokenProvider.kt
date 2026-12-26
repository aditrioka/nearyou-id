package id.nearyou.app.push

import cocoapods.FirebaseMessaging.FIRMessaging
import cocoapods.FirebaseMessaging.FIRMessagingDelegateProtocol
import id.nearyou.app.notifications.NotificationPermissionController
import id.nearyou.app.notifications.NotificationPermissionStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.UIKit.UIApplication
import platform.UIKit.registerForRemoteNotifications
import platform.darwin.NSObject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/**
 * iOS [FcmTokenProvider] actual (`mobile-fcm-token-registration`). The Firebase Messaging Pod import lives
 * ONLY here (the platform-boundary invariant; enforced by `FcmPushSourceGuardTest`).
 *
 * iOS couples token retrieval to APNs: `FIRMessaging.token` resolves only after the app registers for remote
 * notifications, which is of use only with notification authorization. [currentToken] therefore reads the
 * [permission] and never asks for it: the chat thread owns the prompt (`docs/03` § Notification Permission).
 * Without authorization (or no configured `FirebaseApp` because the operator `GoogleService-Info.plist` is
 * absent) it returns `null` — no token, no crash (the registrar maps `null` to `NoTokenAvailable`). The raw
 * token is never logged.
 *
 * NOTE: the iOS target builds only on a Mac (CocoaPods + Xcode); it is not compiled in the Android cloud
 * sandbox. The exact cinterop symbol shapes (`FIRMessaging`, the delegate protocol) are pinned to the
 * `FirebaseMessaging` Pod's generated bindings.
 */
@OptIn(ExperimentalForeignApi::class)
class IosFcmTokenProvider(
    private val permission: NotificationPermissionController,
) : FcmTokenProvider {
    override suspend fun currentToken(): String? =
        withContext(Dispatchers.Main) {
            if (permission.status() != NotificationPermissionStatus.GRANTED) return@withContext null
            try {
                // APNs registration must run on the main thread.
                UIApplication.sharedApplication.registerForRemoteNotifications()
                FIRMessaging.messaging().setDelegate(sharedMessagingDelegate)
                suspendCancellableCoroutine { cont ->
                    FIRMessaging.messaging().tokenWithCompletion { token, error ->
                        if (cont.isActive) cont.resume(if (error != null) null else token)
                    }
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                // No configured FirebaseApp / SDK unavailable — no token, not a crash.
                null
            }
        }

    override val tokenRefreshes: Flow<String> = registrationTokenRefreshes

    private companion object {
        // Bridges the FCM SDK's registration-token rotation callback into [tokenRefreshes]. replay = 0
        // (a refresh while no collector is active is dropped — the next session-active registerCurrentToken()
        // picks up the current token); a small extra buffer absorbs a burst.
        private val tokenRefreshFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
        val registrationTokenRefreshes: Flow<String> = tokenRefreshFlow.asSharedFlow()

        // Retained for the process lifetime (FIRMessaging holds its delegate weakly). Emits the rotated
        // token (never logs it) into the bridge Flow.
        val sharedMessagingDelegate: FIRMessagingDelegateProtocol =
            object : NSObject(), FIRMessagingDelegateProtocol {
                override fun messaging(
                    messaging: FIRMessaging,
                    didReceiveRegistrationToken: String?,
                ) {
                    didReceiveRegistrationToken?.let { tokenRefreshFlow.tryEmit(it) }
                }
            }
    }
}
