package id.nearyou.app.data.profile

import id.nearyou.app.profile.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The signed-in user's own display identity — what a self [id.nearyou.app.ui.components.LetterAvatar] needs. */
data class SelfIdentity(
    val userId: String,
    val username: String,
    val displayName: String,
)

/**
 * App-wide cache of the signed-in user's own display identity (`post-detail-follow-and-self-avatar` D7; a
 * docs/11 § 2.3 app-wide fact, bound as a Koin single). The access token carries only `sub`, so the identity
 * comes from a self profile read: `ProfileRepository.loadProfile` calls [remember] on every read that returns
 * the viewer's own profile (the Profil tab's first read and its resume re-read after an edit), and a consumer
 * that finds no entry reads the self profile once, which fills it. Consumers observe [identity].
 *
 * A consumer uses an identity only when its `userId` matches the signed-in user ([identityFor] does that), so
 * a sign-out and sign-in as another account can never surface the previous account's identity — no logout
 * wiring needed. In memory only.
 */
class SelfProfileCache {
    private val latest = MutableStateFlow<SelfIdentity?>(null)

    /** The latest self identity written through, for any user — match its `userId` before use. */
    val identity: StateFlow<SelfIdentity?> = latest.asStateFlow()

    fun identityFor(selfUserId: String): SelfIdentity? = latest.value?.takeIf { it.userId == selfUserId }

    /** Writes [profile] through when it is the viewer's own; any other profile leaves the cache unchanged. */
    fun remember(profile: UserProfile) {
        if (profile.isSelf) latest.value = SelfIdentity(profile.userId, profile.username, profile.displayName)
    }
}
