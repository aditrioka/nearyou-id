package id.nearyou.app.screens.profileedit

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.FakeProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.routing.ConsentRoute
import id.nearyou.app.screens.routing.EditProfileRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.theme.NearYouTheme
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val MODERATED = "Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."

/**
 * iOS counterpart to the Robolectric `EditProfileScreenTest` — the Edit Profil surface run natively on the
 * iOS simulator (`:mobile:app:iosSimulatorArm64Test`), proving the new `EditProfileRoute` + data seam
 * compile and run on Kotlin/Native (the per-screen `*FlowIosTest` convention): the prefill + counters, a
 * moderated save keeping the text, and a save popping the route under the real `appEntryProvider`.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class EditProfileFlowIosTest {
    private lateinit var editFlow: FakeProfileEditFlow

    private fun installKoin(outcome: ProfileEditOutcome = ProfileEditOutcome.Saved("Raka P", "Penyuka kopi")) {
        editFlow = FakeProfileEditFlow(outcome)
        startFlowTestKoin(
            module {
                single<ProfileEditFlow> { editFlow }
                single<ProfileFlow> { FakeProfileFlow(profileOutcome = editProfileSelf()) }
                single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
            },
        )
    }

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun prefill_showsTheFieldsAndCounters() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertTextContains("Raka Pratama")
            onNodeWithText("12/50").assertExists()
            onNodeWithText("12/160").assertExists()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
        }
    }

    @Test
    fun moderatedSave_showsTheMessage_andKeepsTheText() {
        installKoin(ProfileEditOutcome.Moderated)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("si nama")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_ERROR_TAG).assertTextContains(MODERATED)
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertTextContains("si nama")
        }
    }

    // The parent is ConsentRoute only because it composes on the flowTestDefaults alone; any parent proves
    // the pop + the EditProfileRoute entry on Kotlin/Native.
    @Test
    fun save_underHost_popsTheRoute() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(ConsentRoute, EditProfileRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
            assertEquals(listOf<NavKey>(ConsentRoute), backStack.toList())
            assertEquals(1, editFlow.saveCalls)
        }
    }
}
