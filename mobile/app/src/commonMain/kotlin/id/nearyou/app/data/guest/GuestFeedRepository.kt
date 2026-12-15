package id.nearyou.app.data.guest

/** The guest feed seam `GuestHomeScreen` consumes; tests bind a `FakeGuestFeedFlow`. */
interface GuestFeedFlow {
    suspend fun load(): GuestFeedOutcome
}

/** Every guest load maps to exactly one member (`mobile-guest-browse` § "Guest feed states"). */
sealed interface GuestFeedOutcome {
    data class Loaded(val posts: List<GuestPostDto>) : GuestFeedOutcome

    /** The token's hourly read cap (`upsell.hard`). */
    data object LimitReached : GuestFeedOutcome

    /** The server issues no more guest tokens to this network for now (429 on the session request). */
    data object NetworkLimited : GuestFeedOutcome

    data object Error : GuestFeedOutcome
}

/**
 * Loads the guest feed. A stored token is reused; a stored token the server rejects is replaced once. A
 * rejection of a token that was just issued is an [GuestFeedOutcome.Error], so a load can never loop.
 */
class GuestFeedRepository(
    private val apiClient: GuestApiClient,
    private val tokenStore: GuestTokenStore,
    // Status codes and exception types only, never the token.
    private val diagnosticLog: (String) -> Unit = {},
) : GuestFeedFlow {
    override suspend fun load(): GuestFeedOutcome {
        tokenStore.read()?.let { storedToken ->
            val result = apiClient.fetchGlobal(storedToken)
            if (result != GuestApiResult.HttpError(status = 401)) return result.toOutcome()
            tokenStore.write(null)
        }
        return when (val session = apiClient.createSession()) {
            is GuestApiResult.Success -> {
                tokenStore.write(session.body.guestToken)
                apiClient.fetchGlobal(session.body.guestToken).toOutcome()
            }
            is GuestApiResult.HttpError ->
                if (session.status == 429) GuestFeedOutcome.NetworkLimited else session.toError("guest_session")
            is GuestApiResult.NetworkError -> session.toError("guest_session")
        }
    }

    private fun GuestApiResult<GuestTimelineDto>.toOutcome(): GuestFeedOutcome =
        when {
            this !is GuestApiResult.Success -> toError("guest_feed")
            body.upsell?.hard == true -> GuestFeedOutcome.LimitReached
            else -> GuestFeedOutcome.Loaded(body.posts)
        }

    private fun GuestApiResult<*>.toError(call: String): GuestFeedOutcome {
        when (this) {
            is GuestApiResult.HttpError -> diagnosticLog("${call}_error: status=$status")
            is GuestApiResult.NetworkError -> diagnosticLog("${call}_error: ${cause::class.simpleName}")
            is GuestApiResult.Success -> Unit
        }
        return GuestFeedOutcome.Error
    }
}
