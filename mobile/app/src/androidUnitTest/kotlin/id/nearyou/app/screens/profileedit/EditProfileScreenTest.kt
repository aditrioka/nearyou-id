package id.nearyou.app.screens.profileedit

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.FakeProfileEditFlow
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditOutcome
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.profile.PROFILE_EDIT_TAG
import id.nearyou.app.screens.routing.EditProfileRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.ProfileRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.shell.SHELL_NAV_PROFILE_TAG
import id.nearyou.app.screens.timeline.NEARBY_TIMELINE_LIST_TAG
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml).
private const val MODERATED = "Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."
private const val NAME_RESERVED =
    "Nama ini tidak bisa dipakai karena menyerupai tim NearYouID atau akun sistem. Coba nama lain."
private const val INVALID = "Nama tampilan atau bio tidak valid. Periksa panjangnya, lalu coba lagi."
private const val NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val RATE_LIMITED = "Terlalu banyak percobaan yang gagal. Coba lagi nanti."
private const val DISCARD_TITLE = "Buang perubahan ini?" // post_edit_discard_title
private const val DISCARD_BODY = "Perubahanmu belum disimpan dan akan hilang." // post_edit_discard_body
private const val DISCARD_CONFIRM = "Buang" // post_create_discard_confirm
private const val DISCARD_KEEP = "Lanjut menulis" // post_create_discard_keep
private const val PRIVACY_NOTE = "Lokasi tidak diatur di sini — selalu dari perangkat & disamarkan"

/**
 * Render + behavior coverage of `EditProfileScreen` (profile-edit, mockup frame 8) via the Robolectric CMP
 * UI runner: prefill + code-point counters, the "Simpan" gate, success → `onSaved` once on a double tap,
 * the moderated / reserved-name / invalid / rate-limited / network messages keeping the typed text, the failed-prefill retry, the
 * question before a change is lost, the two-field surface (no username / camera control), and the host pop under the real
 * `appEntryProvider`. In the Release-variant `*ScreenTest` exclude (the test host activity is debug-only).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class EditProfileScreenTest {
    private lateinit var editFlow: FakeProfileEditFlow
    private lateinit var profileFlow: FakeProfileFlow

    private fun installKoin(
        outcome: ProfileEditOutcome = ProfileEditOutcome.Saved("Raka P", "Penyuka kopi"),
        prefill: ProfileOutcome = editProfileSelf(),
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        editFlow = FakeProfileEditFlow(outcome)
        profileFlow = FakeProfileFlow(profileOutcome = prefill)
        startKoin {
            modules(
                module {
                    single<ProfileEditFlow> { editFlow }
                    single<ProfileFlow> { profileFlow }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
                    // The host case pops back to HomeRoute (the AppShellScreen section shell over Nearby).
                    single<NearbyTimelineFlow> { FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(emptyList(), null, null)) }
                    single<LikeFlow> { FakeLikeFlow() }
                    single<ReportSubmitter> { FakeReportSubmitter() }
                    single<BlockSubmitter> { FakeBlockSubmitter() }
                    single<LocationPermissionController> { FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED) }
                    single<ConversationsFlow> { FakeConversationsFlow() }
                    single<NotificationsFlow> { FakeNotificationsFlow() }
                    single { fakeFcmTokenRegistrar() }
                    single<PostDeleteRepository> { FakePostDeleteBackend().repository }
                    single { PostChanges() }
                    // profile-post-tabs: ProfileRoute("self-id") composes the profile's Postingan list.
                    single<ProfilePostsFlow> { FakeProfilePostsFlow() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun prefill_showsBothFieldsWithCounters_andSaveIsDisabled() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertTextContains("Raka Pratama")
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assertTextContains("Penyuka kopi")
            onNodeWithText(PRIVACY_NOTE).assertExists()
            onNodeWithText("12/50").assertExists()
            onNodeWithText("12/160").assertExists()
            onNodeWithText("Ceritakan dirimu singkat").assertDoesNotExist() // only while the bio is empty
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
        }
    }

    @Test
    fun theBioHint_showsOnlyWhileTheBioIsEmpty() {
        installKoin(prefill = editProfileSelf(bio = null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_BIO_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Ceritakan dirimu singkat").assertExists()
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).performTextReplacement("Suka kopi")
            onNodeWithText("Ceritakan dirimu singkat").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun at200Percent_theBarAndTheFieldsAreWhole_andTheEndCanBeReached() {
        installKoin()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            for (text in listOf("Simpan", "Nama tampilan", "12/50", "Bio", "12/160")) {
                val node = onNodeWithText(text, useUnmergedTree = true)
                val layouts = mutableListOf<TextLayoutResult>()
                node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val layout = layouts.single()
                assertEquals(1, layout.lineCount, text)
                assertFalse(layout.didOverflowHeight, text)
                assertTrue(layout.size.width >= layout.multiParagraph.maxIntrinsicWidth, text)
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp, "$text $bounds")
            }
            onNodeWithText(PRIVACY_NOTE).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun saveGate_blankOverLimitUnchangedAndEdgeWhitespaceDisable_aRealChangeEnables() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            val name = onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG)
            name.performTextReplacement("")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
            name.performTextReplacement("😀".repeat(51))
            onNodeWithText("51/50").assertExists()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
            name.performTextReplacement("Raka Pratama")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
            name.performTextReplacement("Raka Pratama  ")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
            name.performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsEnabled()
        }
    }

    @Test
    fun doubleTapSave_issuesOneSave_andInvokesOnSavedOnce() {
        installKoin()
        runComposeUiTest {
            var saved = 0
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = { saved++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            // Hold the PATCH in flight so the second tap lands while the first save is still running.
            editFlow.saveGate = CompletableDeferred()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitForIdle()
            assertEquals(1, editFlow.saveCalls, "the in-flight claim holds across the second tap")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertIsNotEnabled()
            assertEquals(0, saved)
            editFlow.saveGate!!.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { saved > 0 }
            waitForIdle()
            assertEquals(1, saved, "onSaved fires once")
            assertEquals(1, editFlow.saveCalls, "a double tap issues one PATCH")
            assertEquals("Raka P", editFlow.lastDisplayName)
            assertEquals("Penyuka kopi", editFlow.lastBio)
        }
    }

    @Test
    fun moderatedSave_showsTheModerationMessage_keepsTheText_andDoesNotClose() {
        assertFailureKeepsText(ProfileEditOutcome.Moderated, MODERATED)
    }

    @Test
    fun invalidSave_showsTheInvalidInputMessage_andKeepsTheText() {
        assertFailureKeepsText(ProfileEditOutcome.Invalid, INVALID)
    }

    @Test
    fun networkSave_showsTheConnectionMessage_andKeepsTheText() {
        assertFailureKeepsText(ProfileEditOutcome.NetworkError, NETWORK)
    }

    @Test
    fun rateLimitedSave_showsTheRateLimitMessage_andKeepsTheText() {
        assertFailureKeepsText(ProfileEditOutcome.RateLimited, RATE_LIMITED)
    }

    @Test
    fun reservedNameSave_showsItsOwnMessage_andKeepsTheText() {
        assertFailureKeepsText(ProfileEditOutcome.NameReserved, NAME_RESERVED)
    }

    @Test
    fun reservedNameSave_marksTheNameField_untilTheNameIsEdited() {
        installKoin(outcome = ProfileEditOutcome.NameReserved)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            val inErrorState = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("NearYou Official")
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assert(!inErrorState)
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assert(inErrorState)
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assert(!inErrorState)

            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            waitForIdle()
            onNodeWithTag(EDIT_PROFILE_ERROR_TAG).assertDoesNotExist()
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assert(!inErrorState)
        }
    }

    private fun assertFailureKeepsText(
        outcome: ProfileEditOutcome,
        message: String,
    ) {
        installKoin(outcome = outcome)
        runComposeUiTest {
            var saved = 0
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = { saved++ }) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("si nama")
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).performTextReplacement("bio baru")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_ERROR_TAG).assertTextContains(message)
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertTextContains("si nama")
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assertTextContains("bio baru")
            // Only a reserved name is a problem of the name field itself.
            val nameMarked = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assert(if (outcome == ProfileEditOutcome.NameReserved) nameMarked else !nameMarked)
            assertEquals(0, saved, "a failed save never closes the screen")
        }
    }

    @Test
    fun loadingPrefill_showsTheLoadingState_withoutTheEditorOrSave() {
        installKoin()
        profileFlow.loadGate = CompletableDeferred()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_LOADING_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertDoesNotExist()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertDoesNotExist()
            profileFlow.loadGate!!.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_LOADING_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun failedPrefill_showsRetry_andRetryLoadsTheEditor() {
        installKoin(prefill = ProfileOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_LOAD_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertDoesNotExist()
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).assertDoesNotExist()
            profileFlow.profileOutcome = editProfileSelf()
            onNodeWithText("Coba lagi").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).assertTextContains("Raka Pratama")
        }
    }

    @Test
    fun theFormHasExactlyTwoEditableFields_andOnlyCloseAndSaveControls() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = {}, onSaved = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Name + bio only: no username input.
            onAllNodes(hasSetTextAction()).assertCountEquals(2)
            // ✕ + "Simpan" only: no camera / change-photo control on the avatar.
            onAllNodes(hasClickAction() and !hasSetTextAction()).assertCountEquals(2)
            onNodeWithText("raka.jkt", substring = true).assertDoesNotExist()
        }
    }

    // profile-edit § "Leaving the Edit Profil screen asks before unsaved changes are lost".
    @Test
    fun closeWithAChange_asksFirst_andBothAnswersWork() {
        // The name, an emptied name, the bio, an emptied bio.
        val changes =
            listOf(EDIT_PROFILE_NAME_FIELD_TAG to "Raka P", EDIT_PROFILE_NAME_FIELD_TAG to "") +
                listOf(EDIT_PROFILE_BIO_FIELD_TAG to "Suka teh", EDIT_PROFILE_BIO_FIELD_TAG to "")
        for ((field, text) in changes) {
            installKoin()
            runComposeUiTest {
                var closed = 0
                setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = { closed++ }, onSaved = {}) } } }
                waitForTheForm()
                onNodeWithTag(field).performTextReplacement(text)
                onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
                onNodeWithText(DISCARD_TITLE).assertExists()
                onNodeWithText(DISCARD_BODY).assertExists()
                assertEquals(0, closed, "the editor is still open")

                onNodeWithText(DISCARD_KEEP).performClick()
                waitForIdle()
                onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
                onNodeWithTag(field).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text)))

                onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
                onNodeWithText(DISCARD_CONFIRM).performClick()
                waitForIdle()
                assertEquals(1, closed, "Buang closes the editor once")
                assertEquals(0, editFlow.saveCalls, "close never sends the edit")
            }
        }
    }

    @Test
    fun systemBackWithAChange_asksFirst_andBackOnTheDialogKeepsTheText() {
        installKoin()
        underHost { systemBack, backStack ->
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).performTextReplacement("Suka teh")
            waitForIdle()
            runOnUiThread { systemBack.back() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(HomeRoute, EditProfileRoute), backStack.toList())

            runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).fetchSemanticsNodes().isEmpty() }
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assertTextContains("Suka teh")
            assertEquals(2, backStack.size)
        }
    }

    @Test
    fun withoutAChange_theCloseAndSystemBackLeaveAtOnce() {
        // Not touched; changed and changed back; only a space added at the end.
        for (names in listOf(emptyList(), listOf("Raka P", "Raka Pratama"), listOf("Raka Pratama "))) {
            for (byBack in listOf(false, true)) {
                installKoin()
                underHost { systemBack, backStack ->
                    names.forEach { onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement(it) }
                    waitForIdle()
                    if (byBack) runOnUiThread { systemBack.back() } else onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
                    waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
                    onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
                    assertEquals(0, editFlow.saveCalls)
                }
            }
        }
    }

    @Test
    fun aFailedSave_stillAsks() {
        installKoin(outcome = ProfileEditOutcome.NetworkError)
        runComposeUiTest {
            var closed = 0
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = { closed++ }, onSaved = {}) } } }
            waitForTheForm()
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
            onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertExists()
            assertEquals(0, closed)
        }
    }

    // The host slides the editor away after the save, so for a moment its ✕ can still be tapped: here the host never
    // removes it, and the tap must not ask about a text that is saved.
    @Test
    fun aSavedChange_doesNotAsk() {
        installKoin()
        runComposeUiTest {
            var closed = 0
            var saved = 0
            setContent { KoinContext { NearYouTheme { EditProfileScreen(onBack = { closed++ }, onSaved = { saved++ }) } } }
            waitForTheForm()
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { saved == 1 }
            onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
            assertEquals(1, closed)
        }
    }

    // A tapped notification opens a profile over the editor. Back comes while it still slides in: only then are both
    // screens there and both could take it.
    @Test
    fun systemBack_closesTheProfileOverTheEditor_withoutAQuestion() {
        installKoin()
        underHost { systemBack, backStack ->
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).performTextReplacement("Suka teh")
            waitForIdle()
            mainClock.autoAdvance = false
            runOnUiThread { backStack.add(ProfileRoute("other-id")) }
            applyWrites()
            mainClock.advanceTimeBy(100)
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assertExists()
            runOnUiThread { systemBack.back() }
            applyWrites()
            mainClock.autoAdvance = true
            waitUntil(timeoutMillis = 5_000) { backStack.size == 2 }
            waitForIdle()
            assertEquals(listOf(HomeRoute, EditProfileRoute), backStack.toList())
            onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
            onNodeWithTag(EDIT_PROFILE_BIO_FIELD_TAG).assertTextContains("Suka teh")
        }
    }

    @Test
    fun theClose_whileTheEditorSlidesAway_doesNotAskAgain() {
        installKoin()
        underHost { _, backStack ->
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
            onNodeWithText(DISCARD_CONFIRM).assertExists()
            mainClock.autoAdvance = false
            onNodeWithText(DISCARD_CONFIRM).performClick()
            applyWrites()
            mainClock.advanceTimeBy(80)
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
            onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
            applyWrites()
            mainClock.advanceTimeBy(50)
            onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
        }
    }

    private fun ComposeUiTest.waitForTheForm() =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }

    /** With the test clock paused nothing else announces a state write. */
    private fun ComposeUiTest.applyWrites() = runOnUiThread { Snapshot.sendApplyNotifications() }

    /** The editor over [HomeRoute] in the real host, with a system back that a test can press. */
    private fun underHost(block: ComposeUiTest.(FakeSystemBack, NavBackStack<NavKey>) -> Unit) {
        val systemBack = FakeSystemBack()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { TestNavHost(HomeRoute, EditProfileRoute, onBackStack = { backStack = it }) }
                }
            }
            waitForTheForm()
            block(systemBack, backStack)
        }
    }

    // The host half under the REAL appEntryProvider: a save pops [HomeRoute, EditProfileRoute] to [HomeRoute].
    @Test
    fun save_underHost_popsBackToTheOpeningScreen() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, EditProfileRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
            assertEquals(1, editFlow.saveCalls)
        }
    }

    // A ProfileRoute naming the caller (their own card's identity tap) renders the self profile: its
    // "Edit Profil" button pushes EditProfileRoute too (not the no-op default).
    @Test
    fun selfProfileRoute_editProfil_pushesEditProfileRoute() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, ProfileRoute("self-id"), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_EDIT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() == EditProfileRoute }
            assertEquals(listOf(HomeRoute, ProfileRoute("self-id"), EditProfileRoute), backStack.toList())
        }
    }

    // The Profil-section entry end to end under the real appEntryProvider: Profil → "Edit Profil" pushes
    // EditProfileRoute over HomeRoute; a save pops back and the self profile's ON_RESUME re-read shows the
    // new name.
    @Test
    fun profilSection_editProfil_pushes_andASaveShowsTheNewName() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(NEARBY_TIMELINE_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(SHELL_NAV_PROFILE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PROFILE_EDIT_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PROFILE_EDIT_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() == EditProfileRoute }
            assertEquals(listOf(HomeRoute, EditProfileRoute), backStack.toList())

            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_PROFILE_NAME_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
            val readsBeforeSave = profileFlow.loadCalls
            profileFlow.profileOutcome = editProfileSelf(displayName = "Raka P")
            onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
            assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka P").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(profileFlow.loadCalls > readsBeforeSave, "the resumed self profile re-reads")
        }
    }

    // A close during an in-flight save asks nothing and pops once: the save landing afterwards must not pop the screen
    // underneath (from the Profil tab that would empty the stack).
    @Test
    fun closeDuringASave_popsOnceWithoutAQuestion_andTheLateSaveDoesNotPopAgain() {
        for (byBack in listOf(false, true)) {
            installKoin()
            underHost { systemBack, backStack ->
                onNodeWithTag(EDIT_PROFILE_NAME_FIELD_TAG).performTextReplacement("Raka P")
                editFlow.saveGate = CompletableDeferred()
                onNodeWithTag(EDIT_PROFILE_SAVE_TAG).performClick()
                waitForIdle()
                if (byBack) runOnUiThread { systemBack.back() } else onNodeWithTag(EDIT_PROFILE_CLOSE_TAG).performClick()
                waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
                onNodeWithTag(EDIT_PROFILE_DISCARD_DIALOG_TAG).assertDoesNotExist()
                editFlow.saveGate!!.complete(Unit)
                waitForIdle()
                assertEquals(listOf<NavKey>(HomeRoute), backStack.toList())
                assertEquals(1, editFlow.completedSaves, "the save still commits after the close")
            }
        }
    }
}
