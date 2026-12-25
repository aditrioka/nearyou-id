package id.nearyou.app.screens.post

import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.billing.confirmedPremiumSession
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.post.FakePostEditFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.post.PostEditOutcome
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.screens.paywall.FakePurchaseController
import id.nearyou.app.screens.routing.EditPostRoute
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.app.ui.components.PREMIUM_ACTIVATING_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.PREMIUM_ACTIVATING_DIALOG_TAG
import kotlinx.coroutines.CompletableDeferred
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val CTA_CANCEL = "Batal" // cta_cancel
private const val DISCARD_TITLE = "Buang perubahan ini?" // post_edit_discard_title
private const val DISCARD_BODY = "Perubahanmu belum disimpan dan akan hilang." // post_edit_discard_body
private const val DISCARD_CONFIRM = "Buang" // post_create_discard_confirm
private const val DISCARD_KEEP = "Lanjut menulis" // post_create_discard_keep

/**
 * Render + interaction coverage of `EditPostScreen` (task 7.3), driven by `FakePostEditFlow`: the editor
 * is prefilled with the current content + the Save action gates on non-empty content; a success invokes
 * `onPostEdited` with the updated content (the caller pops); a `403` raises the "Aktifkan Premium" upsell
 * (the reactive gate, NOT an error); a non-premium failure renders the inline error banner. The
 * outcome→UiState projection is covered purely by `EditPostViewModelTest`. In the Release-variant exclude.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalTestApi::class)
class EditPostScreenTest {
    // confirmedPurchase (#517): bind a session whose purchase is confirmed (the webhook-lag window).
    private fun installKoin(
        editFlow: PostEditFlow,
        confirmedPurchase: Boolean = false,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        // PurchaseController: the host-push test navigates onward to PaywallRoute (Unconfigured fail-soft).
        startKoin {
            modules(
                module {
                    single { editFlow }
                    single<PurchaseController> { FakePurchaseController(OfferingsResult.Unavailable) }
                    if (confirmedPurchase) single<PremiumEntitlementSession> { confirmedPremiumSession() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun route(initialContent: String = "isi awal") = EditPostRoute(postId = "p1", initialContent = initialContent)

    @Test
    fun editor_isPrefilled_andSaveEnabledForNonEmptyContent() {
        installKoin(FakePostEditFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}) } } }
            val field = onNodeWithTag(EDIT_POST_FIELD_TAG).assertTextEquals("isi awal").getUnclippedBoundsInRoot()
            onNodeWithTag(EDIT_POST_SAVE_TAG).assertIsEnabled()
            onNodeWithText("Edit postingan").assertExists() // post_edit_title
            val counter = onNodeWithText("8/280").getUnclippedBoundsInRoot()
            assertTrue(counter.top >= field.bottom, "the counter $counter stands in the bar below the field $field")
        }
    }

    // mobile-post-editing § "The text field has the cursor when the editor opens".
    @Test
    fun theField_hasTheFocusAndTheCursorBehindTheText_andTheScreenSaysItsName() {
        installKoin(FakePostEditFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}) } } }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(hasTestTag(EDIT_POST_FIELD_TAG) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Edit postingan")).assertExists()
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextInput(" baru")
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertTextEquals("isi awal baru")
        }
    }

    // mobile-post-editing § "A screen reader says the name of the editor first".
    @Test
    fun withAScreenReader_theFieldTakesTheFocusAfterTheNameOfTheScreen() {
        val accessibility = RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java)
        shadowOf(accessibility).setTouchExplorationEnabled(true)
        installKoin(FakePostEditFlow())
        runComposeUiTest {
            mainClock.autoAdvance = false
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}) } } }
            mainClock.advanceTimeBy(900)
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertIsNotFocused()
            mainClock.advanceTimeBy(300)
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertIsFocused()
        }
    }

    // The text can come back from outside, for example a cleared field: the same text typed again is still a change.
    @Test
    fun plainField_tellsOfEveryChangedText_andNotOfAMovedCursor() {
        var value by mutableStateOf("halo")
        val told = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    PlainTextField(
                        value = value,
                        onValueChange = {
                            told += it
                            value = it
                        },
                        placeholder = "Tulis",
                        modifier = Modifier.testTag("field"),
                    )
                }
            }
            onNodeWithTag("field").performTextInputSelection(TextRange(0))
            waitForIdle()
            assertEquals(emptyList(), told)
            onNodeWithTag("field").performTextInput("a")
            assertEquals(listOf("ahalo"), told)
            runOnIdle { value = "" }
            waitForIdle()
            onNodeWithTag("field").performTextInput("ahalo")
            assertEquals(listOf("ahalo", "ahalo"), told)
        }
    }

    @Test
    fun at200PercentText_saveStaysInsideTheBar() {
        installKoin(FakePostEditFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                            EditPostScreen(route = route(), onBack = {}, onPostEdited = {})
                        }
                    }
                }
            }
            val save = onNodeWithTag(EDIT_POST_SAVE_TAG).getUnclippedBoundsInRoot()
            assertTrue(save.top >= 0.dp && save.bottom <= BarHeight, "$save is inside the bar")
        }
    }

    @Test
    fun emptyInitialContent_disablesSave() {
        installKoin(FakePostEditFlow())
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        EditPostScreen(
                            route = route(initialContent = ""),
                            onBack = {},
                            onPostEdited = {},
                        )
                    }
                }
            }
            onNodeWithTag(EDIT_POST_SAVE_TAG).assertIsNotEnabled()
        }
    }

    @Test
    fun submit_success_invokesOnPostEditedWithUpdatedContent() {
        var edited: String? = null
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.Success("isi baru")))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = { edited = it }) } } }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { edited != null }
            assertEquals("isi baru", edited)
        }
    }

    @Test
    fun submit_premiumRequired_showsActivatePremiumUpsell() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}) } } }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(EDIT_POST_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).assertExists()
        }
    }

    // cap-upsell-parity (mobile-post-editing § Premium gating): the upsell CTA dismisses AND invokes the
    // hoisted onActivatePremium exactly once — no longer a dismiss-only dead end.
    @Test
    fun premiumUpsellCta_invokesOnActivatePremiumOnce_andDismisses() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired))
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}, onActivatePremium = { activated++ }) }
                }
            }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(EDIT_POST_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).performClick()
            waitForIdle()
            assertEquals(1, activated, "the CTA opens the paywall via the host")
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun premiumUpsellDismiss_doesNotOpenThePaywall() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired))
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}, onActivatePremium = { activated++ }) }
                }
            }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(EDIT_POST_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(CTA_CANCEL).performClick()
            waitForIdle()
            assertEquals(0, activated, "dismiss only dismisses")
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).assertDoesNotExist()
        }
    }

    // #517: after a confirmed purchase the 403 is the server tier lagging the webhook — the upsell becomes
    // the activating notice ("Tutup" only, never the paywall) and the typed edit survives for a retry.
    @Test
    fun confirmedPurchase_premiumRequired_showsActivatingNotice_keepsTheEdit() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired), confirmedPurchase = true)
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}, onActivatePremium = { activated++ }) }
                }
            }
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(PREMIUM_ACTIVATING_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Premium sedang diaktifkan").assertExists()
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).assertDoesNotExist()
            onNodeWithTag(PREMIUM_ACTIVATING_DIALOG_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(PREMIUM_ACTIVATING_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, activated, "the activating notice never opens the paywall")
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertTextEquals("isi baru")
        }
    }

    // The host-push half under the REAL appEntryProvider: the edit gate pushes PaywallRoute(EDIT_GATE).
    @Test
    fun premiumUpsellCta_underHost_pushesPaywallRouteEditGate() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(route(), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_SAVE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_PREMIUM_CTA_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.EDIT_GATE), backStack.last())
        }
    }

    // A back during an in-flight edit pops once: the edit landing afterwards must not pop the screen
    // underneath too (the guarded pop in appEntryProvider). The parent is any route that composes here.
    @Test
    fun backDuringAnEdit_popsOnce_andTheLateSuccessDoesNotPopAgain() {
        val gate = CompletableDeferred<Unit>()
        val flow = FakePostEditFlow(editGate = gate)
        installKoin(flow)
        lateinit var backStack: NavBackStack<NavKey>
        val parent = PaywallRoute(PaywallEntry.EDIT_GATE)
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(parent, route(), onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_SAVE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
            gate.complete(Unit)
            waitForIdle()
            assertEquals(listOf<NavKey>(parent), backStack.toList())
            assertEquals(1, flow.editCount)
        }
    }

    // mobile-post-editing § "Leaving the editor asks before unsaved changes are lost".
    @Test
    fun closeWithAChange_asksFirst_andBothAnswersWork() {
        for (text in listOf("isi baru", "")) {
            var closed = 0
            val flow = FakePostEditFlow()
            installKoin(flow)
            runComposeUiTest {
                setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = { closed++ }, onPostEdited = {}) } } }
                onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement(text)
                onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
                onNodeWithText(DISCARD_TITLE).assertExists()
                onNodeWithText(DISCARD_BODY).assertExists()
                assertEquals(0, closed, "the editor is still open")

                onNodeWithText(DISCARD_KEEP).performClick()
                waitForIdle()
                onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
                val keepsTheText = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))
                onNodeWithTag(EDIT_POST_FIELD_TAG).assert(keepsTheText)

                onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
                onNodeWithText(DISCARD_CONFIRM).performClick()
                waitForIdle()
                assertEquals(1, closed, "Buang closes the editor once")
                assertEquals(0, flow.editCount, "no edit is sent")
            }
        }
    }

    @Test
    fun systemBackWithAChange_asksFirst_andBackOnTheDialogKeepsTheText() {
        installKoin(FakePostEditFlow())
        underHost { systemBack, backStack ->
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            waitForIdle()
            runOnUiThread { systemBack.back() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_DISCARD_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(below, route()), backStack.toList())

            runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_DISCARD_DIALOG_TAG).fetchSemanticsNodes().isEmpty() }
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertTextEquals("isi baru")
            assertEquals(2, backStack.size)
        }
    }

    @Test
    fun withoutAChange_theCloseAndSystemBackLeaveAtOnce() {
        // Not touched; changed and changed back; only a space added at the end.
        for (texts in listOf(emptyList(), listOf("isi baru", "isi awal"), listOf("isi awal "))) {
            for (byBack in listOf(false, true)) {
                installKoin(FakePostEditFlow())
                underHost { systemBack, backStack ->
                    texts.forEach { onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement(it) }
                    waitForIdle()
                    if (byBack) runOnUiThread { systemBack.back() } else onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
                    waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
                    onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
                }
            }
        }
    }

    @Test
    fun aSaveInFlight_leavesAtOnce_withoutAQuestion() {
        for (byBack in listOf(false, true)) {
            val flow = FakePostEditFlow(editGate = CompletableDeferred())
            installKoin(flow)
            underHost { systemBack, backStack ->
                onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
                onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
                waitForIdle()
                assertEquals(1, flow.editCount)
                if (byBack) runOnUiThread { systemBack.back() } else onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
                waitUntil(timeoutMillis = 5_000) { backStack.size == 1 }
                onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
            }
        }
    }

    // The host slides the editor away after the save, so for a moment its ✕ can still be tapped: here the host never
    // removes it, and the tap must not ask about a text that is saved.
    @Test
    fun aSavedChange_doesNotAsk() {
        var closed = 0
        var edited = 0
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.Success("isi baru")))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = { closed++ }, onPostEdited = { edited++ }) } }
            }
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { edited == 1 }
            onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
            onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
            waitForIdle()
            onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
            assertEquals(1, closed)
        }
    }

    @Test
    fun aFailedSave_stillAsks() {
        var closed = 0
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.PremiumRequired))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = { closed++ }, onPostEdited = {}) } } }
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(EDIT_POST_PREMIUM_CTA_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(CTA_CANCEL).performClick()
            waitForIdle()
            onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
            onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertExists()
            assertEquals(0, closed)
        }
    }

    // Back comes while the paywall still slides in: only then are both screens there and both could take it.
    @Test
    fun systemBack_closesThePaywallOverTheEditor_withoutAQuestion() {
        installKoin(FakePostEditFlow())
        underHost { systemBack, backStack ->
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            waitForIdle()
            mainClock.autoAdvance = false
            runOnUiThread { backStack.add(PaywallRoute(PaywallEntry.EDIT_GATE)) }
            applyWrites()
            mainClock.advanceTimeBy(100)
            onNodeWithTag(EDIT_POST_FIELD_TAG).assertExists()
            runOnUiThread { systemBack.back() }
            applyWrites()
            mainClock.autoAdvance = true
            waitUntil(timeoutMillis = 5_000) { backStack.size == 2 }
            waitForIdle()
            assertEquals(listOf(below, route()), backStack.toList())
            onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun theClose_whileTheEditorSlidesAway_doesNotAskAgain() {
        installKoin(FakePostEditFlow())
        underHost { _, backStack ->
            onNodeWithTag(EDIT_POST_FIELD_TAG).performTextReplacement("isi baru")
            onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
            onNodeWithText(DISCARD_CONFIRM).assertExists()
            mainClock.autoAdvance = false
            onNodeWithText(DISCARD_CONFIRM).performClick()
            applyWrites()
            mainClock.advanceTimeBy(80)
            assertEquals(listOf<NavKey>(below), backStack.toList())
            onNodeWithTag(EDIT_POST_BACK_TAG).performClick()
            applyWrites()
            mainClock.advanceTimeBy(50)
            onNodeWithTag(EDIT_POST_DISCARD_DIALOG_TAG).assertDoesNotExist()
            assertEquals(listOf<NavKey>(below), backStack.toList())
        }
    }

    private val below = PaywallRoute(PaywallEntry.POST_CAP)

    /** With the test clock paused nothing else announces a state write. */
    private fun ComposeUiTest.applyWrites() = runOnUiThread { Snapshot.sendApplyNotifications() }

    /** The editor over [below] in the real host, with a system back that a test can press. */
    private fun underHost(block: ComposeUiTest.(FakeSystemBack, NavBackStack<NavKey>) -> Unit) {
        val systemBack = FakeSystemBack()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides systemBack) {
                    KoinContext { TestNavHost(below, route(), onBackStack = { backStack = it }) }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(EDIT_POST_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            block(systemBack, backStack)
        }
    }

    @Test
    fun submit_windowExpired_showsInlineError() {
        installKoin(FakePostEditFlow(editOutcome = PostEditOutcome.WindowExpired))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { EditPostScreen(route = route(), onBack = {}, onPostEdited = {}) } } }
            onNodeWithTag(EDIT_POST_SAVE_TAG).performClick()
            waitUntil(timeoutMillis = 2_000) { onAllNodesWithTag(EDIT_POST_ERROR_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(EDIT_POST_ERROR_TAG).assertExists()
        }
    }
}
