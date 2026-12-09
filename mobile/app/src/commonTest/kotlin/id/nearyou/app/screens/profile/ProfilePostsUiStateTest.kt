package id.nearyou.app.screens.profile

import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.timeline.fakeGlobalPost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** The pure `profilePostsUiState` projection (`mobile-profile-post-tabs`). */
class ProfilePostsUiStateTest {
    private val none = emptySet<String>()

    @Test
    fun projectionCoversEveryState() {
        val loaded = ProfilePostsOutcome.Loaded(listOf(fakeGlobalPost(id = "p1")), null)
        assertEquals(ProfilePostsUiState.Loading, profilePostsUiState(loaded, isInitialLoad = true, none))
        assertEquals(ProfilePostsUiState.Loading, profilePostsUiState(null, isInitialLoad = false, none))
        assertIs<ProfilePostsUiState.Content>(profilePostsUiState(loaded, false, none))
        assertEquals(ProfilePostsUiState.Empty, profilePostsUiState(ProfilePostsOutcome.Loaded(emptyList(), null), false, none))
        assertEquals(ProfilePostsUiState.Private, profilePostsUiState(ProfilePostsOutcome.Private, false, none))
        assertEquals(ProfilePostsUiState.NotFound, profilePostsUiState(ProfilePostsOutcome.NotFound, false, none))
        assertEquals(ProfilePostsUiState.Error, profilePostsUiState(ProfilePostsOutcome.NetworkError, false, none))
        assertEquals(ProfilePostsUiState.Error, profilePostsUiState(ProfilePostsOutcome.Error, false, none))
        assertEquals(ProfilePostsUiState.SessionRedirect, profilePostsUiState(ProfilePostsOutcome.SessionExpired, false, none))
    }

    @Test
    fun sessionDeletedPostsAreFiltered_andCanEmptyTheList() {
        val loaded = ProfilePostsOutcome.Loaded(listOf(fakeGlobalPost(id = "P1"), fakeGlobalPost(id = "P2")), "c2")
        val one = assertIs<ProfilePostsUiState.Content>(profilePostsUiState(loaded, false, setOf("P1")))
        assertEquals(listOf("P2"), one.posts.map { it.id })
        assertEquals(ProfilePostsUiState.Empty, profilePostsUiState(loaded, false, setOf("P1", "P2")))
    }

    @Test
    fun theCardProjectionCarriesNoAuthorUuidOrCoordinates() {
        val post = fakeGlobalPost(id = "p1", authorUserId = "AUTHOR-SENTINEL", latitude = -6.2101, longitude = 106.8456)
        val content =
            assertIs<ProfilePostsUiState.Content>(profilePostsUiState(ProfilePostsOutcome.Loaded(listOf(post), null), false, none))
        val rendered = content.toString()
        assertFalse(rendered.contains("AUTHOR-SENTINEL"), "the author UUID must not reach the UI state: $rendered")
        assertFalse(rendered.contains("-6.2101"), "latitude must not reach the UI state: $rendered")
        assertFalse(rendered.contains("106.8456"), "longitude must not reach the UI state: $rendered")
    }
}
