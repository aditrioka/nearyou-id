package id.nearyou.app.screens.auth

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.roundToIntRect
import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.auth.SignUpOutcome
import id.nearyou.app.screens.routing.AgeGateRoute
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.screens.routing.RootRoute
import id.nearyou.app.screens.routing.SignInRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.age_gate_title
import id.nearyou.resources.generated.resources.age_gate_under18_blocked
import id.nearyou.resources.generated.resources.cta_create_account
import id.nearyou.resources.generated.resources.signup_error_account_exists
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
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
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TITLE = "Verifikasi usia kamu"
private const val DOB_LABEL = "Tanggal lahir"
private const val CREATE_CTA = "Buat akun"
private const val INVITE_CODE_LABEL = "Kode undangan (opsional)" // mobile-referral optional field
private const val LOGO_DESC = "NearYouID" // brand-logo contentDescription (app_name)
private const val SIGNIN_CTA = "Masuk dengan Google" // SignInScreen CTA — proves the absent-identity re-route landed
private const val BLOCKED_COPY = "Platform ini hanya tersedia untuk pengguna usia 18 tahun ke atas."
private const val ACCOUNT_EXISTS_COPY = "Akun sudah terdaftar. Silakan masuk."
private const val NETWORK_COPY = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val TERMS = "Dengan membuat akun, kamu menyetujui Ketentuan Layanan dan Kebijakan Privasi."
private const val TERMS_ADDRESS = "https://nearyou.id/ketentuan-layanan"
private const val PRIVACY_ADDRESS = "https://nearyou.id/kebijakan-privasi"
private const val RETRY = "Coba lagi"
private const val PICK_DATE = "Pilih tanggal lahir"
private const val CONTINUE = "Lanjut"
private const val CANCEL = "Batal"
private const val BACK_DESC = "Kembali"

/** The calendar opens in the month of "today", so a day of August needs no paging through months. */
private val TODAY_AUGUST = LocalDate(2026, 8, 31)

/**
 * Render coverage of `AgeGateScreen` via the Robolectric-backed CMP UI runner (Mobile #4 +
 * `mobile-nav-swap-to-navigation3` tasks 7.1 / 7.4 / 7.10 / 7.12 / 7.15), migrated off Voyager. The
 * verified identity is read from the in-memory `PendingSignupIdentity` holder (seeded via the test
 * Koin module, NOT a constructor arg). The DOB-validation + outcome→state projection is covered by
 * `AgeGateUiStateTest`; the holder primitive by `PendingSignupIdentityTest`; and the terminal-exit
 * clear/navigate decision (Success / AccountExists clear + route; retryable survives) by the pure
 * `AgeGateOutcomeHandlerTest`; leaving with back by `RootRouterScreenTest`. This suite verifies the composable renders the
 * canonical strings, leaks no PII, does not auto-fire signup on entry, and — the process-death guard
 * — re-routes to SignIn (and leaves the holder cleared) on a restored back stack with an absent
 * identity.
 *
 * `@Suppress("DEPRECATION")` + `KoinContext`: see `SignInScreenTest` for why this is retained for
 * the multi-test JVM startKoin/stopKoin cycle.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
// A phone: the default 320 x 470 dp window cannot hold the date dialog.
@Config(sdk = [33], qualifiers = "w411dp-h914dp-mdpi")
@OptIn(ExperimentalTestApi::class)
class AgeGateScreenTest {
    private lateinit var fake: FakeAuthFlow
    private lateinit var holder: PendingSignupIdentity
    private val today = LocalDate(2026, 5, 31)
    private var backs = 0
    private val opened = mutableListOf<String>()

    private fun installKoin(
        signUpOutcome: SignUpOutcome = SignUpOutcome.Success,
        seedIdentity: String? = "g-id",
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakeAuthFlow(signUpOutcome = signUpOutcome)
        // Capture the holder instance so the process-death guard test can assert it ends up cleared.
        holder = PendingSignupIdentity().apply { if (seedIdentity != null) set(seedIdentity) }
        startKoin {
            modules(
                module {
                    single<AuthFlow> { fake }
                    single { holder }
                    // The absent-identity guard re-routes to SignInRoute, which koinInjects this (D5).
                    single { PendingReturnDestination() }
                    single { AppealSession() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // 7.1 + mobile-referral 5.5 — initial render shows title + DOB label + create-account CTA + brand
    // logo + the OPTIONAL invite-code field (age_gate_invite_code_label).
    @Test
    fun initialRender_showsTitleDobLabelCreateCtaAndLogo() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AgeGateScreen(onSignedUp = {}, onExitToSignIn = {}, onBack = {}, today = today) } } }
            onNodeWithText(TITLE).assertExists()
            onNodeWithText(DOB_LABEL).assertExists()
            onNodeWithText(CREATE_CTA).assertExists()
            onNodeWithContentDescription(LOGO_DESC).assertExists()
            onNodeWithText(INVITE_CODE_LABEL).assertExists()
        }
    }

    // mobile-referral 5.5 — the optional invite-code field is non-blocking: it renders and is editable,
    // and entering text leaves the create-account CTA present (the CTA is gated solely by the DOB, proven
    // rigorously at the VM layer by AgeGateViewModelTest.emptyInviteCode_withSubmittableDob_keepsTheCtaEnabled).
    @Test
    fun inviteCodeField_isEditableAndDoesNotRemoveTheCta() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AgeGateScreen(onSignedUp = {}, onExitToSignIn = {}, onBack = {}, today = today) } } }
            onNodeWithText(INVITE_CODE_LABEL).assertExists().performTextInput("a3f7k2mq")
            waitForIdle()
            onNodeWithText("a3f7k2mq", substring = true).assertExists() // the typed code is reflected in the field
            onNodeWithText(CREATE_CTA).assertExists() // the CTA still renders with a filled invite field
        }
    }

    // 7.15 — merely reaching/composing AgeGateScreen does NOT invoke the signup flow (and thus no
    // second Google ceremony): the held id_token is used only on a CTA tap, not on entry.
    @Test
    fun composingScreen_doesNotAutoFireSignup() {
        installKoin()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AgeGateScreen(onSignedUp = {}, onExitToSignIn = {}, onBack = {}, today = today) } } }
            waitForIdle()
            assertEquals(0, fake.signUpInvocationCount, "signup must not fire on screen entry")
        }
    }

    // 7.10 — no age-gate UI renders the Google PII nor the held id_token. Structural: the screen reads
    // ONLY the id_token from the holder (never email/displayName), every banner is a static Res.string
    // key (proven by AgeGateUiStateTest), and the id_token is used only in the request body.
    @Test
    fun screen_rendersNoGooglePiiNorIdToken() {
        installKoin(SignUpOutcome.Blocked, seedIdentity = "g-id-SENTINEL")
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { AgeGateScreen(onSignedUp = {}, onExitToSignIn = {}, onBack = {}, today = today) } } }
            waitForIdle()
            onNodeWithText("g-id-SENTINEL", substring = true).assertDoesNotExist()
            onNodeWithText("test@example.com", substring = true).assertDoesNotExist()
            onNodeWithText("Test User", substring = true).assertDoesNotExist()
        }
    }

    // 7.4 — restored back stack on AgeGateRoute with an EMPTY PendingSignupIdentity (it did not survive
    // process death) re-routes to SignInRoute, does NOT render the signup form, and leaves the holder
    // cleared (mobile-age-gate § "Restored back stack on AgeGateRoute with absent identity ..."). Hosted
    // in the real TestNavHost so the one-shot re-route (replaceAll(SignInRoute)) is exercised end-to-end.
    @Test
    fun restoredBackStackOnAgeGateRoute_absentIdentity_reRoutesToSignIn_andDoesNotRenderForm() {
        installKoin(seedIdentity = null)
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(RootRoute, SignInRoute, AgeGateRoute) } }
            waitForIdle()
            onNodeWithText(SIGNIN_CTA).assertExists() // the absent-identity guard re-routed to SignInRoute…
            onNodeWithText(TITLE).assertDoesNotExist() // …and the signup form was NOT rendered.
            assertNull(holder.peek(), "the absent-identity guard leaves the holder cleared")
        }
    }

    private fun ComposeUiTest.show(fontScale: Float = 1f) {
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalUriHandler provides
                    object : UriHandler {
                        override fun openUri(uri: String) {
                            opened += uri
                        }
                    },
            ) {
                KoinContext {
                    NearYouTheme {
                        AgeGateScreen(onSignedUp = {}, onExitToSignIn = {}, onBack = { backs++ }, today = TODAY_AUGUST)
                    }
                }
            }
        }
    }

    /** Year first, then the day, in the month of "today". Material names a day by its full date. */
    private fun ComposeUiTest.pickDate() {
        onNodeWithText(DOB_LABEL).performClick()
        onNodeWithText("1998").performClick()
        onNodeWithText("August 17, 1998", substring = true).performClick()
        onNodeWithText(CONTINUE).performClick()
    }

    // mobile-age-gate § "The date is written out, the wire format stays".
    @Test
    fun theDateIsWrittenOut_andSentUnchanged() {
        installKoin()
        runComposeUiTest {
            show()
            pickDate()
            onNodeWithText("17 Agustus 1998").assertIsDisplayed()
            onNodeWithText("1998-08-17").assertDoesNotExist()
            onNodeWithText(CREATE_CTA).performClick()
            waitForIdle()
        }
        assertEquals("1998-08-17", fake.lastDateOfBirth.toString())
    }

    // mobile-age-gate § "The calendar opens on the list of years".
    @Test
    fun theCalendarOpensOnTheYears_withNoneMarked() {
        installKoin()
        runComposeUiTest {
            show()
            onNodeWithText(DOB_LABEL).performClick()
            // Over and under 18 in the first view: the list does not steer towards a year that passes.
            onNodeWithText("1994").assertIsDisplayed().assertIsNotSelected()
            onNodeWithText("2010").assertIsDisplayed().assertIsNotSelected()
            onAllNodes(isSelected()).assertCountEquals(0)
            onNodeWithText("1998").performClick()
            onNodeWithTag(DOB_YEARS_TAG).assertDoesNotExist()
            onNodeWithText("August 1998").assertIsDisplayed()
        }
    }

    // Reopened, the list stands at the chosen year.
    @Test
    fun theChosenYearIsMarked_whenTheCalendarIsOpenedAgain() {
        installKoin()
        runComposeUiTest {
            show()
            pickDate()
            onNodeWithText(DOB_LABEL).performClick()
            onNodeWithText("1998").assertIsDisplayed().assertIsSelected()
        }
    }

    // mobile-age-gate § "Closing without a date changes nothing".
    @Test
    fun closingTheYearsWithoutADate_changesNothing() {
        installKoin()
        runComposeUiTest {
            show()
            listOf(CONTINUE, CANCEL).forEach { button ->
                onNodeWithText(DOB_LABEL).performClick()
                onNodeWithText(button).performClick()
                onNodeWithTag(DOB_YEARS_TAG).assertDoesNotExist()
                onNodeWithText(PICK_DATE).assertIsDisplayed()
                onNodeWithText(CREATE_CTA).assertIsNotEnabled()
            }
        }
    }

    // Four digits beside each other in three columns: at 200% on a narrow phone "2000" lost its last digit.
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_keepsTheYearsWhole() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithText(DOB_LABEL).performClick()
            val results = mutableListOf<TextLayoutResult>()
            onNodeWithText("2000", useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action!!(results)
            assertTrue(results.single().getLineRight(0) <= results.single().size.width, "2000 is cut off")
            assertEquals(1, results.single().lineCount)
        }
    }

    // Material's own list of years, behind the month in the calendar, hides its text from semantics. Cut off, 2003 and
    // 2004 both read "200".
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_keepsTheYearsWhole_behindTheMonthToo() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithText(DOB_LABEL).performClick()
            onNodeWithText("1998").performClick()
            onNodeWithText("August 1998").performClick()
            waitForIdle()
            // Drawn by hand: Robolectric cannot serve `captureToImage`.
            val dialog = ShadowDialog.getLatestDialog().window!!.decorView
            val drawn = Bitmap.createBitmap(dialog.width, dialog.height, Bitmap.Config.ARGB_8888)
            dialog.draw(Canvas(drawn))
            val pixels = { year: String ->
                val box = onNodeWithText(year, substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInWindow.roundToIntRect()
                val colors = IntArray(box.width * box.height)
                drawn.getPixels(colors, 0, box.width, box.left, box.top, box.width, box.height)
                colors.toList()
            }
            assertTrue(pixels("2003").toSet().size > 1, "nothing is drawn")
            assertNotEquals(pixels("2003"), pixels("2004"), "the last digit is cut off")
        }
    }

    // Material's own headline stays on one line and read "Tanggal yang" (Samsung A17).
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_keepsTheHeadlineWhole_inEveryView() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            val views =
                listOf(
                    { onNodeWithTag(DOB_YEARS_TAG).assertIsDisplayed() },
                    { onNodeWithText("1998").performClick() },
                    { onNodeWithContentDescription("Ketik tanggal").performClick() },
                )
            views.forEach { open ->
                onNodeWithText(DOB_LABEL).performClick()
                open()
                val results = mutableListOf<TextLayoutResult>()
                onNodeWithText("Tanggal yang dipilih", useUnmergedTree = true)
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult]
                    .action!!(results)
                assertFalse(results.single().didOverflowHeight, "the headline is cut off")
                onNodeWithText(CANCEL).performClick()
            }
        }
    }

    // The taller headline must not cost a week: August 1998 fills all six rows of the calendar.
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_keepsTheFirstAndLastWeekWhole() {
        installKoin()
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithText(DOB_LABEL).performClick()
            onNodeWithText("1998").performClick()
            val assertWhole = { day: String ->
                val node = onNodeWithText(day, substring = true).fetchSemanticsNode()
                assertEquals(node.size.height, node.boundsInRoot.height.roundToInt(), "$day is cut off")
            }
            assertWhole("August 1, 1998")
            onNodeWithText("August 17, 1998", substring = true).performTouchInput { swipeUp(startY = centerY, endY = centerY - 200f) }
            assertWhole("August 31, 1998")
        }
    }

    // The pencil of the first view leads to the field for typing the date.
    @Test
    fun theDateCanBeTyped() {
        installKoin()
        runComposeUiTest {
            show()
            onNodeWithText(DOB_LABEL).performClick()
            onNodeWithContentDescription("Ketik tanggal").performClick()
            onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("08171998")
            onNodeWithText(CONTINUE).performClick()
            onNodeWithText("17 Agustus 1998").assertIsDisplayed()
        }
    }

    // mobile-age-gate § "The sentence is there before an account can be made".
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theTermsStandAboveTheButton_fromTheStart() {
        installKoin()
        runComposeUiTest {
            show()
            assertWhollyShown(TERMS)
            assertTermsDirectlyAbove(CREATE_CTA)
            onNodeWithText(CREATE_CTA).assertIsNotEnabled()
        }
    }

    // mobile-age-gate § "Each link opens its own page".
    @Test
    fun theLinksOpenTheTermsAndThePrivacyPolicy_andLoseNothing() {
        installKoin()
        runComposeUiTest {
            show()
            pickDate()
            onNodeWithText(INVITE_CODE_LABEL).performTextInput("a3f7k2mq")
            onNodeWithText(TERMS).performFirstLinkClick { TERMS.substring(it.start, it.end) == "Ketentuan Layanan" }
            onNodeWithText(TERMS).performFirstLinkClick { TERMS.substring(it.start, it.end) == "Kebijakan Privasi" }
            assertEquals(listOf(TERMS_ADDRESS, PRIVACY_ADDRESS), opened)
            onNodeWithText("17 Agustus 1998").assertExists()
            onNodeWithText("a3f7k2mq", substring = true).assertExists()
        }
        assertEquals(0, fake.signUpInvocationCount)
    }

    // mobile-age-gate § "The sentence stays after a failed attempt".
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theTermsStay_afterAFailedAttempt() {
        installKoin(SignUpOutcome.RetryableError)
        runComposeUiTest {
            show()
            pickDate()
            onNodeWithText(CREATE_CTA).performClick()
            assertWhollyShown(NETWORK_COPY)
            assertWhollyShown(TERMS)
            assertTermsDirectlyAbove(RETRY)
        }
    }

    /** Above the button with only the footer's own spacing between them, so not with the message in between. */
    private fun ComposeUiTest.assertTermsDirectlyAbove(button: String) {
        val terms = onNodeWithText(TERMS).fetchSemanticsNode().boundsInRoot
        val gap = onNodeWithText(button).fetchSemanticsNode().boundsInRoot.top - terms.bottom
        assertTrue(gap in 0f..16f, "$gap dp between the sentence and the button")
    }

    // mobile-age-gate § "The CTA stays reachable after a refusal at large text".
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun afterARefusalAtLargeText_messageAndCtaAreInView() {
        installKoin(SignUpOutcome.Blocked)
        runComposeUiTest {
            show(fontScale = 2f)
            pickDate()
            onNodeWithText(CREATE_CTA).performClick()
            assertWhollyShown(BLOCKED_COPY)
            assertWhollyShown(TERMS)
            assertWhollyShown(CREATE_CTA)
            onNodeWithText(TITLE).performScrollTo()
            assertWhollyShown(TITLE)
            assertWhollyShown(CREATE_CTA)
        }
    }

    // mobile-age-gate § "Everything can be reached in a low window".
    @Test
    @Config(qualifiers = "w891dp-h360dp-land-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inALowWindow_messageAndCtaCanBeScrolledTo() {
        installKoin(SignUpOutcome.Blocked)
        runComposeUiTest {
            show(fontScale = 2f)
            onNodeWithText(DOB_LABEL).performScrollTo().performClick()
            // The last year over 18 and the first under it, in this window too.
            onNodeWithText("2008").assertIsDisplayed()
            onNodeWithText("2009").assertIsDisplayed()
            // Typed: the month calendar is higher than this window.
            onNodeWithContentDescription("Ketik tanggal").performClick()
            onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("08171998")
            onNodeWithText(CONTINUE).performClick()
            onNodeWithText(CREATE_CTA).performScrollTo().performClick()
            waitForIdle()
            onNodeWithText(CREATE_CTA).performScrollTo()
            assertWhollyShown(CREATE_CTA)
            assertWhollyShown(TERMS)
            assertWhollyShown(BLOCKED_COPY)
            dragToTheTop()
            assertWhollyShown(TITLE)
        }
    }

    /** In a low window the page scrolls as a whole: `performScrollTo` only moves the content's own, idle scroll. */
    private fun ComposeUiTest.dragToTheTop() = repeat(4) { onRoot().performTouchInput { swipeDown(startY = centerY, endY = bottom - 1f) } }

    // mobile-age-gate § "A message does not move the rows".
    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aMessageDoesNotMoveTheRows() {
        installKoin(SignUpOutcome.RetryableError)
        runComposeUiTest {
            show()
            pickDate()
            val places = { cta: String ->
                listOf(DOB_LABEL, INVITE_CODE_LABEL, TERMS, cta).map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
            }
            val before = places(CREATE_CTA)
            onNodeWithText(CREATE_CTA).performClick()
            onNodeWithText(NETWORK_COPY).assertIsDisplayed()
            assertEquals(before, places(RETRY))
        }
    }

    // mobile-age-gate § "Back leaves the age check without a half-finished sign-up".
    @Test
    fun theBackArrow_waitsForARunningSignUp() {
        installKoin(SignUpOutcome.RetryableError)
        fake.gate = CompletableDeferred()
        runComposeUiTest {
            show()
            onNodeWithContentDescription(BACK_DESC).assertIsEnabled()
            pickDate()
            onNodeWithText(CREATE_CTA).performClick()
            onNodeWithContentDescription(BACK_DESC).assertIsNotEnabled()
            fake.gate!!.complete(Unit)
            onNodeWithText(NETWORK_COPY).assertIsDisplayed()
            onNodeWithContentDescription(BACK_DESC).assertIsEnabled().performClick()
            assertEquals(1, backs)
        }
    }

    /** Displayed in full: `assertIsDisplayed` accepts a node of which one line is visible. */
    private fun ComposeUiTest.assertWhollyShown(text: String) {
        val node = onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f, "$text is cut off")
    }

    // 7.12 — the Mobile #4 strings carry their exact canonical Bahasa Indonesia copy. Captured via
    // `stringResource` (the same runtime-resolution path the render assertions rely on).
    @Test
    fun mobile4Strings_haveExactCanonicalText() {
        var blocked = ""
        var createCta = ""
        var accountExists = ""
        var title = ""
        runComposeUiTest {
            setContent {
                blocked = stringResource(Res.string.age_gate_under18_blocked)
                createCta = stringResource(Res.string.cta_create_account)
                accountExists = stringResource(Res.string.signup_error_account_exists)
                title = stringResource(Res.string.age_gate_title)
            }
            waitForIdle()
        }
        assertEquals(BLOCKED_COPY, blocked)
        assertEquals(CREATE_CTA, createCta)
        assertEquals(ACCOUNT_EXISTS_COPY, accountExists)
        assertEquals(TITLE, title)
    }
}
