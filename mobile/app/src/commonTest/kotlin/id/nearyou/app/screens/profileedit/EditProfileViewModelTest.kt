package id.nearyou.app.screens.profileedit

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.data.profile.FakeProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `profile-edit` D6 — [EditProfileViewModel]: prefill from the self read, retry after a failed read, the
 * synchronous in-flight claim (double tap → one save), and each save outcome's state. A `backgroundScope`
 * collector activates the `WhileSubscribed` share (the `UsernameCustomizationViewModelTest` pattern).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EditProfileViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun vm(
        editFlow: FakeProfileEditFlow = FakeProfileEditFlow(),
        profileFlow: FakeProfileFlow = FakeProfileFlow(profileOutcome = editProfileSelf()),
        selfId: String? = "self-id",
    ) = EditProfileViewModel(editFlow, profileFlow, FakeSelfUserIdProvider(selfId))

    @Test
    fun prefillsBothFieldsFromTheSelfRead() =
        runTest(dispatcher) {
            val profileFlow = FakeProfileFlow(profileOutcome = editProfileSelf())
            val viewModel = vm(profileFlow = profileFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            val s = viewModel.uiState.value
            assertEquals(EditProfilePhase.Editing, s.phase)
            assertEquals("self-id", profileFlow.loadedUserId)
            assertEquals("Raka Pratama", s.displayName)
            assertEquals("Penyuka kopi", s.bio)
            assertEquals(12, s.displayNameCount)
            assertEquals(12, s.bioCount)
            assertFalse(s.saveEnabled, "nothing changed yet")
        }

    @Test
    fun aNullBioPrefillsEmpty() =
        runTest(dispatcher) {
            val viewModel = vm(profileFlow = FakeProfileFlow(profileOutcome = editProfileSelf(bio = null)))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals("", viewModel.uiState.value.bio)
        }

    @Test
    fun aFailedReadShowsLoadErrorAndRetryLoadsTheEditor() =
        runTest(dispatcher) {
            val profileFlow = FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError)
            val viewModel = vm(profileFlow = profileFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(EditProfilePhase.LoadError, viewModel.uiState.value.phase)

            profileFlow.profileOutcome = editProfileSelf()
            viewModel.retry()
            advanceUntilIdle()
            assertEquals(EditProfilePhase.Editing, viewModel.uiState.value.phase)
            assertEquals("Raka Pratama", viewModel.uiState.value.displayName)
        }

    @Test
    fun aDoubleTapOnRetryLoadsOnce() =
        runTest(dispatcher) {
            val profileFlow = FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError)
            val viewModel = vm(profileFlow = profileFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(1, profileFlow.loadCalls)

            profileFlow.profileOutcome = editProfileSelf()
            profileFlow.loadGate = CompletableDeferred()
            viewModel.retry()
            viewModel.retry()
            assertEquals(EditProfilePhase.Loading, viewModel.uiState.value.phase)
            profileFlow.loadGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, profileFlow.loadCalls, "the second tap is a no-op while the retry is in flight")
            assertEquals(EditProfilePhase.Editing, viewModel.uiState.value.phase)
            viewModel.retry()
            assertEquals(2, profileFlow.loadCalls, "retry never reloads over the editor")
        }

    // docs/11 §2.2 must-complete write: leaving the screen (the Nav3 pop clears the entry's ViewModelStore)
    // mid-save does not cancel the PATCH.
    @Test
    fun aSaveInFlightCompletesAfterTheViewModelIsCleared() =
        runTest(dispatcher) {
            val editFlow = FakeProfileEditFlow().apply { saveGate = CompletableDeferred() }
            val viewModel = vm(editFlow = editFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onDisplayNameChange("Raka P")
            viewModel.save()
            ViewModelStore().apply {
                put("editProfile", viewModel)
                clear()
            }
            editFlow.saveGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, editFlow.completedSaves, "the PATCH ran to completion")
        }

    @Test
    fun aMissingSelfIdShowsLoadError() =
        runTest(dispatcher) {
            val viewModel = vm(selfId = null)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            assertEquals(EditProfilePhase.LoadError, viewModel.uiState.value.phase)
        }

    @Test
    fun aDoubleTapIssuesOneSave_thenSavedRaisesTheOneShot() =
        runTest(dispatcher) {
            val editFlow = FakeProfileEditFlow().apply { saveGate = CompletableDeferred() }
            val viewModel = vm(editFlow = editFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onDisplayNameChange("Raka P")
            viewModel.save()
            viewModel.save()
            assertTrue(viewModel.uiState.value.isSaving)
            editFlow.saveGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, editFlow.saveCalls, "the in-flight claim is synchronous")
            assertEquals("Raka P", editFlow.lastDisplayName)
            assertEquals("Penyuka kopi", editFlow.lastBio)
            assertTrue(viewModel.uiState.value.saved)
            assertFalse(viewModel.uiState.value.saveEnabled, "a committed save cannot be re-sent")
            viewModel.save()
            assertEquals(1, editFlow.saveCalls)
        }

    @Test
    fun eachFailureShowsItsMessageAndKeepsTheText() =
        runTest(dispatcher) {
            val cases =
                listOf(
                    ProfileEditOutcome.Moderated to EditProfileError.MODERATED,
                    ProfileEditOutcome.NameReserved to EditProfileError.NAME_RESERVED,
                    ProfileEditOutcome.Invalid to EditProfileError.INVALID,
                    ProfileEditOutcome.RateLimited to EditProfileError.RATE_LIMITED,
                    ProfileEditOutcome.NetworkError to EditProfileError.NETWORK,
                )
            for ((outcome, expected) in cases) {
                val viewModel = vm(editFlow = FakeProfileEditFlow(outcome))
                backgroundScope.launch { viewModel.uiState.collect {} }
                advanceUntilIdle()
                viewModel.onDisplayNameChange("si kasar")
                viewModel.onBioChange("bio baru")
                viewModel.save()
                advanceUntilIdle()
                val s = viewModel.uiState.value
                assertEquals(expected, s.error)
                assertEquals("si kasar", s.displayName)
                assertEquals("bio baru", s.bio)
                assertFalse(s.saved)
                assertFalse(s.isSaving)
                assertTrue(s.saveEnabled, "the user can fix and retry")
            }
        }

    @Test
    fun typingClearsTheInlineError() =
        runTest(dispatcher) {
            val viewModel = vm(editFlow = FakeProfileEditFlow(ProfileEditOutcome.NetworkError))
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.onDisplayNameChange("Raka P")
            viewModel.save()
            advanceUntilIdle()
            assertEquals(EditProfileError.NETWORK, viewModel.uiState.value.error)
            viewModel.onBioChange("x")
            assertNull(viewModel.uiState.value.error)
        }

    @Test
    fun saveIsANoOpWhenNothingChanged() =
        runTest(dispatcher) {
            val editFlow = FakeProfileEditFlow()
            val viewModel = vm(editFlow = editFlow)
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()
            viewModel.save()
            advanceUntilIdle()
            assertEquals(0, editFlow.saveCalls)
        }
}
