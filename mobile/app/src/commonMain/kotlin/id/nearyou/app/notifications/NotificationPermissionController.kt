package id.nearyou.app.notifications

/**
 * Compose-free, platform-free notification-permission status. Mirrors `LocationPermissionStatus`
 * (`mobile-location-permission-flow`): Android terminal-denial collapses into [DENIED]; a not-yet-asked
 * state is [NOT_DETERMINED] (the gate to show the `notif_permission_rationale` rationale once).
 */
enum class NotificationPermissionStatus {
    GRANTED,
    DENIED,
    NOT_DETERMINED,
}

/**
 * The commonMain seam for the OS notification-permission ceremony (`mobile-chat-screen` task 9.4), with
 * Android / iOS actuals bound in each `platformModule` — mirroring the `LocationPermissionController`
 * testability idiom (a `FakeNotificationPermissionController` drives tests). Platform-free by contract:
 * this interface references NO platform notification API.
 *
 * It is independent of FCM token registration + actual push delivery (deferred — Non-Goals): this only
 * surfaces the permission prompt so a user who later wires push has already granted it. On Android < 33
 * (no runtime notification permission) the actual reports [NotificationPermissionStatus.GRANTED].
 */
interface NotificationPermissionController {
    /**
     * True where the OS prompt comes straight away, without the in-app rationale before it. iOS lists the app under
     * Settings > Notifications only after the OS prompt was shown, so a user who closed the rationale could never
     * switch notifications on. Android always has that switch.
     */
    val asksWithoutRationale: Boolean get() = false

    /** The current OS notification-permission status. Cheap and side-effect-free (shows no prompt). */
    suspend fun status(): NotificationPermissionStatus

    /** Fires the OS permission prompt and suspends until the user responds, returning the result. */
    suspend fun request(): NotificationPermissionStatus
}

/**
 * Per-install one-shot guard for the first-send notification-permission rationale (`mobile-chat` §
 * "First-send notification-permission prompt"). The claimed flag is persisted on the device, so the
 * rationale shows once per install — not once per process (#494). Platform impls bound in each
 * `platformModule` (non-secret flag → plain key-value storage): `AndroidNotificationPromptOneShot`
 * (SharedPreferences) / `IosNotificationPromptOneShot` (NSUserDefaults).
 */
interface NotificationPromptOneShot {
    /** Returns true exactly once per install (the first call), then false — the caller shows the rationale on true. */
    suspend fun claim(): Boolean
}
