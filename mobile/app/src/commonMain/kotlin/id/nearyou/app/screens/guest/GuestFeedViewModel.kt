package id.nearyou.app.screens.guest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.data.guest.GuestFeedOutcome
import id.nearyou.app.data.guest.GuestPostDto
import id.nearyou.app.ui.components.PostCardModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The guest feed's states (`mobile-guest-browse` § "Guest feed states"). */
sealed interface GuestFeedUiState {
    data object Loading : GuestFeedUiState

    data class Content(val posts: List<PostCardModel>) : GuestFeedUiState

    data object Empty : GuestFeedUiState

    data object LimitReached : GuestFeedUiState

    data object NetworkLimited : GuestFeedUiState

    data object Error : GuestFeedUiState
}

fun guestFeedUiState(outcome: GuestFeedOutcome): GuestFeedUiState =
    when (outcome) {
        is GuestFeedOutcome.Loaded ->
            if (outcome.posts.isEmpty()) GuestFeedUiState.Empty else GuestFeedUiState.Content(outcome.posts.map { it.toCardModel() })
        GuestFeedOutcome.LimitReached -> GuestFeedUiState.LimitReached
        GuestFeedOutcome.NetworkLimited -> GuestFeedUiState.NetworkLimited
        GuestFeedOutcome.Error -> GuestFeedUiState.Error
    }

private fun GuestPostDto.toCardModel() =
    PostCardModel(
        id = id,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        content = content,
        cityName = cityName,
        distanceM = null,
        createdAt = createdAt,
        likedByViewer = false,
        replyCount = replyCount,
        likeCount = likeCount,
        editedAt = editedAt,
    )

/**
 * Loads the guest feed once per `GuestHomeRoute` entry, then only on a refresh or retry: every load uses
 * the hourly cap. The entry's ViewModel store keeps the feed while the sign-in screen is on top.
 */
class GuestFeedViewModel(
    private val flow: GuestFeedFlow,
) : ViewModel() {
    private val _uiState = MutableStateFlow<GuestFeedUiState>(GuestFeedUiState.Loading)
    val uiState: StateFlow<GuestFeedUiState> = _uiState.asStateFlow()

    /** Drives only the pull-to-refresh indicator; [uiState] keeps the current content meanwhile. */
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    init {
        load()
    }

    /** Pull-to-refresh and retry. Ignored while a load is running. */
    fun reload() {
        if (_isRefreshing.value || _uiState.value == GuestFeedUiState.Loading) return
        _isRefreshing.value = true
        load()
    }

    private fun load() {
        viewModelScope.launch {
            _uiState.value = guestFeedUiState(flow.load())
            _isRefreshing.value = false
        }
    }
}
