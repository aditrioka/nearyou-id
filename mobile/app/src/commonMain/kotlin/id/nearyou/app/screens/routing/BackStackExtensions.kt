package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey

/**
 * Clears the back stack to a single [key] — the Nav3 equivalent of Voyager's `replaceAll`, used at
 * every auth boundary (`RootRouter` → Home/GuestHome, sign-in success → Home, age-gate success → Consent,
 * account-exists → SignIn, session-expiry → SignIn) so there is NO back-navigation across an auth
 * boundary (design Decision 6). In-auth transitions use `add(key)` (push) and [close]
 * (pop) on the back stack.
 */
fun NavBackStack<NavKey>.replaceAll(key: NavKey) {
    clear()
    add(key)
}

/**
 * Pops the top entry, but never the last one: `NavDisplay` throws on an empty stack, and a back press can still
 * arrive from a frame that was drawn while there was an entry below.
 */
fun NavBackStack<NavKey>.popUnlessLast() {
    if (size > 1) removeLastOrNull()
}

/**
 * Closes the page [route], and only while it is on top. Its buttons stay pressable while it animates away, and a save
 * can finish after it closed: neither may pop the page below, or the last entry, which closes the app.
 */
fun NavBackStack<NavKey>.close(route: NavKey) {
    if (size > 1 && last() == route) removeAt(lastIndex)
}

/**
 * The auth/sign-in-flow routes (the guest home included) — the destinations that MUST NOT be captured as a post-re-auth return
 * target (restoring into the auth flow makes no sense) and MUST NOT host the session-expired notice
 * (mobile-session-expiry-and-proactive-refresh, design D5). `SessionExpiryEffect` falls back to
 * `HomeRoute` when the captured top is one of these.
 */
fun NavKey.isAuthRoute(): Boolean =
    this is RootRoute || this is GuestHomeRoute || this is SignInRoute || this is AgeGateRoute || this is ConsentRoute ||
        this is OnboardingRoute

/**
 * Restore the back stack after a successful re-authentication (mobile-session-expiry-and-proactive-refresh,
 * design D5). [destination] is the route captured before the involuntary re-route (or `null` → Home):
 *  - `null` or `HomeRoute` → just `[HomeRoute]`.
 *  - any non-Home destination (e.g. a `PostDetailRoute` the user was viewing) → `[HomeRoute, destination]`,
 *    so the section shell sits beneath the restored overlay and back-press returns to it.
 *
 * A restored destination that needs fresh data simply re-fetches on mount (design D5).
 */
fun NavBackStack<NavKey>.restoreAfterReauth(destination: NavKey?) {
    clear()
    add(HomeRoute)
    if (destination != null && destination != HomeRoute) {
        add(destination)
    }
}

/**
 * Opens [thread] from the conversation list, "Pesan baru" or, on a wide tablet, a push notification. On a wide tablet a
 * thread may stand beside the list already: another one replaces it, and the same one stays as it is.
 */
fun NavBackStack<NavKey>.openConversation(thread: ChatThreadRoute) {
    val open = if (size == 2) last() as? ChatThreadRoute else null
    when {
        open == null -> add(thread)
        open.conversationId != thread.conversationId -> this[1] = thread
    }
}

/**
 * The chat thread's "Lihat profil" (`chat-thread-header-menu`): when the entry under the top one is already
 * `ProfileRoute(userId)` (the thread was opened from that profile's "Kirim pesan"), pop back to it instead of stacking
 * a second copy of the same profile; otherwise push it.
 */
fun NavBackStack<NavKey>.openProfile(userId: String) {
    val target = ProfileRoute(userId)
    if (size >= 2 && this[size - 2] == target) removeAt(size - 1) else add(target)
}
