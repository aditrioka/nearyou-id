package id.nearyou.app.screens.profileedit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The `EditProfileRoute`-scoped ViewModel (`profile-edit` D6). On entry it resolves the self id and prefills
 * both fields from the self profile read (the `UsernameCustomizationViewModel` precedent); a failed read
 * shows the error state with [retry]. [save] claims the in-flight flag synchronously (a double tap issues one
 * PATCH) and runs the write under `NonCancellable` (docs/11 §2.2 must-complete writes). Exposes ONE
 * `StateFlow<EditProfileUiState>` projected by [editProfileUiState]. Holds user-typed text only in memory;
 * logs nothing.
 */
class EditProfileViewModel(
    private val flow: ProfileEditFlow,
    private val profileFlow: ProfileFlow,
    private val selfUserIdProvider: SelfUserIdProvider,
) : ViewModel() {
    private data class VmState(
        val phase: EditProfilePhase = EditProfilePhase.Loading,
        val username: String = "",
        val loadedDisplayName: String = "",
        val loadedBio: String = "",
        val displayName: String = "",
        val bio: String = "",
        val isSaving: Boolean = false,
        val error: EditProfileError? = null,
        val saved: Boolean = false,
    )

    private val state = MutableStateFlow(VmState())

    val uiState: StateFlow<EditProfileUiState> =
        state
            .map { it.toUiState() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), state.value.toUiState())

    init {
        load()
    }

    private fun VmState.toUiState(): EditProfileUiState =
        editProfileUiState(
            phase = phase,
            username = username,
            displayName = displayName,
            bio = bio,
            loadedDisplayName = loadedDisplayName,
            loadedBio = loadedBio,
            isSaving = isSaving,
            error = error,
            saved = saved,
        )

    private fun load() {
        state.update { it.copy(phase = EditProfilePhase.Loading) }
        viewModelScope.launch {
            val outcome = selfUserIdProvider.selfUserId()?.let { profileFlow.loadProfile(it) }
            if (outcome is ProfileOutcome.Loaded) {
                val profile = outcome.profile
                val bio = profile.bio.orEmpty()
                state.update {
                    it.copy(
                        phase = EditProfilePhase.Editing,
                        username = profile.username,
                        loadedDisplayName = profile.displayName,
                        loadedBio = bio,
                        displayName = profile.displayName,
                        bio = bio,
                    )
                }
            } else {
                state.update { it.copy(phase = EditProfilePhase.LoadError) }
            }
        }
    }

    /** Re-runs the on-entry self read after a failure; a no-op unless the read failed (a double tap loads once). */
    fun retry() {
        if (state.value.phase == EditProfilePhase.LoadError) load()
    }

    fun onDisplayNameChange(raw: String) = state.update { it.copy(displayName = raw, error = null) }

    fun onBioChange(raw: String) = state.update { it.copy(bio = raw, error = null) }

    fun save() {
        val current = state.value
        if (!current.toUiState().saveEnabled) return
        state.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            val outcome =
                try {
                    withContext(NonCancellable) { flow.save(current.displayName, current.bio) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    ProfileEditOutcome.NetworkError
                }
            state.update {
                when (outcome) {
                    is ProfileEditOutcome.Saved -> it.copy(isSaving = false, saved = true)
                    ProfileEditOutcome.Moderated -> it.copy(isSaving = false, error = EditProfileError.MODERATED)
                    ProfileEditOutcome.NameReserved -> it.copy(isSaving = false, error = EditProfileError.NAME_RESERVED)
                    ProfileEditOutcome.Invalid -> it.copy(isSaving = false, error = EditProfileError.INVALID)
                    ProfileEditOutcome.RateLimited -> it.copy(isSaving = false, error = EditProfileError.RATE_LIMITED)
                    ProfileEditOutcome.NetworkError -> it.copy(isSaving = false, error = EditProfileError.NETWORK)
                }
            }
        }
    }
}
