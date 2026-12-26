package id.nearyou.app.appeal

import id.nearyou.app.auth.SignInOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.time.Instant

/**
 * In-memory holder for the limited **appeal token** captured from a banned/suspended `403` (`{ error,
 * appeal_token, suspended_until }`), at sign-in or when the server refuses to refresh a live session.
 * Registered as a Koin `single` so those writers, the sign-in screen and the appeal screen's ViewModel
 * (readers) share one instance — the `PendingSignupIdentity` precedent.
 *
 * **Security:** the appeal token is a credential, so — exactly like the verified `id_token` in
 * `PendingSignupIdentity` — it MUST NOT live on a `NavKey` (the Nav3 back stack is serialized to disk on
 * iOS). Holding it in process memory only reproduces that privacy guarantee. Never persisted, logged, or
 * rendered. Because it is in-memory only, it does NOT survive process death — which is what makes a
 * restored back stack on the appeal route fall back to re-sign-in (a fresh token is re-minted at sign-in).
 *
 * [peek] is a non-clearing read so an in-screen retryable error can resubmit with the same token. [clear]
 * drops it on a terminal exit (e.g. an approved appeal → re-sign-in, or a rejected token). [isHeld] exposes
 * only the token's presence (never its value): the sign-in screen's banned state lasts until it drops
 * or a sign-in re-check replaces that state (#648).
 */
class AppealSession {
    private class Held(val token: String, val ban: SignInOutcome.Banned)

    private val held = MutableStateFlow<Held?>(null)

    /** Whether a token is held. A drop to `false` = the appeal flow ended in re-sign-in (#581). */
    val isHeld: Flow<Boolean> = held.map { it != null }.distinctUntilChanged()

    /** The ban the held token belongs to: the state a new sign-in screen starts in while a token is held. */
    val ban: SignInOutcome.Banned? get() = held.value?.ban

    /** Stores the limited appeal token of a banned/suspended `403`, from a sign-in or from a refused refresh.
     *  [suspendedUntil] is `null` for a permanent ban. */
    fun set(
        token: String,
        suspendedUntil: Instant? = null,
    ) {
        held.value = Held(token, SignInOutcome.Banned(suspendedUntil))
    }

    /** Non-clearing read — the held appeal token, or `null` (process death / not on the banned path / cleared). */
    fun peek(): String? = held.value?.token

    /** Drops the held token. Idempotent. */
    fun clear() {
        held.value = null
    }
}
