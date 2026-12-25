package id.nearyou.app

import androidx.compose.ui.window.ComposeUIViewController
import id.nearyou.app.push.installPushTapDelegate

/**
 * iOS bridge to the shared Compose UI.
 *
 * iOS two-layer call chain:
 *   1. Swift `iOSApp.init()` (`iosApp/iosApp/iOSApp.swift`) MUST call `doInitKoin()`
 *      (from `id.nearyou.app.di`) BEFORE the SwiftUI `WindowGroup` body builds.
 *      Initializes Koin so that subsequent screens can resolve dependencies via
 *      `koinInject()` / `koinScreenModel<T>()` without a "Koin not started" crash.
 *   2. Swift `ContentView` (`iosApp/iosApp/ContentView.swift`) MUST instantiate this
 *      [MainViewController] via `UIViewControllerRepresentable`. `ContentView` SHALL NOT
 *      render its own SwiftUI product UI; it is a pure bridge wrapper.
 *
 * If a UIKit `AppDelegate` is introduced later (e.g., for push-notification handling),
 * the `doInitKoin()` call moves into `application(_:didFinishLaunchingWithOptions:)`.
 */
@Suppress("ktlint:standard:function-naming")
fun MainViewController(): platform.UIKit.UIViewController {
    // mobile-push-message-handling (task 6.1): the notification-tap delegate feeds the shared
    // resolver's nav signal. Idempotent + inert without operator Firebase/APNs config.
    installPushTapDelegate()
    val token = platform.Foundation.NSProcessInfo.processInfo.environment["NY_TOKEN"] as? String
    if (token != null) {
        val koin = org.koin.mp.KoinPlatformTools.defaultContext().get()
        kotlinx.coroutines.runBlocking {
            koin.get<id.nearyou.app.auth.TokenStore>().write(id.nearyou.app.auth.TokenPair(token, token, 4_102_444_800_000L))
        }
    }
    return ComposeUIViewController { App() }
}
