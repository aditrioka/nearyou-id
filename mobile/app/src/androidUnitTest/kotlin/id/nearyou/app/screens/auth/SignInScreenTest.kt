package id.nearyou.app.screens.auth

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.FakeAuthFlow
import id.nearyou.app.auth.SignInOutcome
import id.nearyou.app.screens.routing.FaqRoute
import id.nearyou.app.screens.routing.GuestHomeRoute
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.screens.routing.SignInRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val HEADLINE = "Lihat yang terjadi di sekitarmu" // onboarding_nearby_title
private const val CTA_GOOGLE = "Masuk dengan Google"
private const val CTA_RETRY = "Coba lagi"

// signin_screen_title — retained in the catalog but NO LONGER RENDERED (mockup frame 13,
// mobile-mockup-visual-conformance); asserted absent in the initial-render test.
private const val TITLE = "Masuk ke NearYouID"
private const val DISCLOSURE = "Akun Google dan akun Apple terpisah. Satu identifier = satu akun NearYouID"
private const val ERR_NO_ACCOUNT = "Akun belum terdaftar. Daftar dulu lewat pembaruan aplikasi berikutnya."
private const val ERR_BANNED =
    "Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru." // signin_error_banned
private const val ERR_SUSPENDED = "Akun kamu sedang ditangguhkan sementara. Kamu bisa mengajukan banding." // signin_error_suspended
private const val ERR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val SESSION_EXPIRED = "Sesi kamu berakhir. Masuk lagi untuk lanjut." // signin_session_expired
private const val AGE_GATE_TITLE = "Verifikasi usia kamu" // AgeGateScreen title — proves the 404 navigation landed
private const val FAQ = "Pertanyaan umum" // faq_title
private const val APPEAL_ENTRY = "Ajukan banding" // content-moderation-appeal: the banned-state appeal entry (appeal_title)

/**
 * Render + interaction coverage of `SignInScreen` via the Robolectric-backed CMP UI runner
 * (§6.7 a/b/c/d/e/i), migrated off Voyager. On-screen states (initial / tap / banned / network / PII)
 * compose the `SignInScreen(onSignedIn, onNoAccount)` composable directly with recording lambdas; the
 * 404→age-gate navigation is asserted by hosting the real [TestNavHost] over `SignInRoute` and
 * verifying the AgeGate surface lands (the screen sets `PendingSignupIdentity` then appends
 * `AgeGateRoute`). The platform-agnostic outcome→state mapping is also covered by `SignInUiStateTest`.
 *
 * Koin is started BEFORE `runComposeUiTest` (the composition's `koinInject` captures the scope
 * eagerly). `@Suppress("DEPRECATION")`: `KoinContext` is deprecated in koin-compose ("setup with
 * startKoin()"), but that assumes a clean single-start. In this multi-test JVM the global-context
 * fallback caches a stale/closed scope across the per-test startKoin/stopKoin cycle, so `koinInject`
 * hits a closed scope without an explicit re-bind. `KoinContext` re-binds the composition to the
 * freshly-started test Koin; keep it until koin-compose offers a non-deprecated test seam.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class SignInScreenTest {
    private lateinit var fake: FakeAuthFlow

    private fun installKoin(
        outcome: SignInOutcome,
        involuntary: Boolean = false,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fake = FakeAuthFlow(outcome = outcome)
        // capture(null) marks the holder as an involuntary terminal-401 re-route (D5); the default
        // (no capture) is a fresh launch. SignInScreen reads wasInvoluntary() to show the notice.
        val returnDestination = PendingReturnDestination().apply { if (involuntary) capture(null) }
        startKoin {
            modules(
                module {
                    single<AuthFlow> { fake }
                    // SignInScreen sets this on the 404 path; AgeGateScreen reads it after navigation.
                    single { PendingSignupIdentity() }
                    single { returnDestination }
                    single { AppealSession() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    // 6.7a — initial render shows CTA + disclosure and NO text title (frame 13: the large
    // brand logo is the sole header; mobile-mockup-visual-conformance MODIFIED scenario).
    @Test
    fun initialRender_showsCtaAndDisclosureWithoutTitle() {
        installKoin(SignInOutcome.Cancelled)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).assertExists()
            onNodeWithText(TITLE).assertDoesNotExist()
            onNodeWithText(DISCLOSURE).assertExists()
        }
    }

    // 6.7b — tapping the CTA invokes AuthFlow.signInWithGoogle().
    @Test
    fun tappingCta_invokesSignIn() {
        installKoin(SignInOutcome.Cancelled)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            assertEquals(1, fake.signInInvocationCount)
        }
    }

    // 7.11 (Mobile #4 MODIFIED 404 routing) — NoAccount sets the in-memory identity + navigates to
    // AgeGateScreen; NO signin_error_no_account banner is shown on SignInScreen. Hosted in the real
    // TestNavHost so the actual SignInRoute → AgeGateRoute transition is exercised end-to-end.
    @Test
    fun noAccount_navigatesToAgeGate_withNoSignInBanner() {
        installKoin(SignInOutcome.NoAccount("g-id"))
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(SignInRoute) } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            // Landed on AgeGateScreen (its title renders, fed by the in-memory PendingSignupIdentity)…
            onNodeWithText(AGE_GATE_TITLE).assertExists()
            // …and the retired no-account banner is NOT shown anywhere.
            onNodeWithText(ERR_NO_ACCOUNT).assertDoesNotExist()
        }
    }

    // signin-banned-cta-recheck (#648, replaces 6.7d's tap-rejection) — a permanent Banned renders the banned
    // banner with the CTA ENABLED, and a second tap re-enters signInWithGoogle (a re-check of the account).
    @Test
    fun bannedOutcome_keepsCtaEnabled_andASecondTapReChecks() {
        installKoin(SignInOutcome.Banned(suspendedUntil = null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()

            onNodeWithText(ERR_BANNED).assertExists()
            onNodeWithText(CTA_GOOGLE).assertIsEnabled()

            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            assertEquals(2, fake.signInInvocationCount, "the banned CTA re-runs sign-in")
            onNodeWithText(ERR_BANNED).assertExists()
        }
    }

    // #648 — the account was unbanned while the banned screen stayed open: the re-check signs the user in.
    @Test
    fun bannedOutcome_reCheckAfterUnban_invokesOnSignedIn() {
        installKoin(SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z")))
        var signedIn = 0
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = { signedIn++ }, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            onNodeWithText(ERR_SUSPENDED).assertExists()

            fake.outcome = SignInOutcome.Success
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            assertEquals(1, signedIn, "a lifted ban routes Home via onSignedIn")
        }
    }

    // mobile-session-expiry-and-proactive-refresh (D5) — an involuntary terminal-401 re-route renders the
    // session-expired notice, DISTINCT from the connectivity banner (signin_error_network not shown).
    @Test
    fun involuntaryEntry_rendersSessionExpiredNotice_notNetworkCopy() {
        installKoin(SignInOutcome.Cancelled, involuntary = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(SESSION_EXPIRED).assertExists()
            onNodeWithText(ERR_NETWORK).assertDoesNotExist()
        }
    }

    // A fresh launch (no involuntary re-route) shows NEITHER the session-expired notice nor the network copy.
    @Test
    fun freshLaunch_rendersNoSessionExpiredNotice() {
        installKoin(SignInOutcome.Cancelled, involuntary = false)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(SESSION_EXPIRED).assertDoesNotExist()
            onNodeWithText(ERR_NETWORK).assertDoesNotExist()
        }
    }

    // 6.7e — NetworkError swaps the CTA label to the retry copy and shows the network banner.
    @Test
    fun networkErrorOutcome_showsRetryLabelAndNetworkBanner() {
        installKoin(SignInOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            onNodeWithText(ERR_NETWORK).assertExists()
            onNodeWithText(CTA_RETRY).assertExists()
        }
    }

    // 6.7i — no error-state UI renders Google email / displayName. Structural: the screen never
    // receives PII (AuthRepository consumes it only for the API body; SignInOutcome carries none).
    // Uses Banned (a state that REMAINS on SignInScreen) — 404 no longer produces a SignInScreen
    // error state (it sets PendingSignupIdentity and navigates to AgeGateRoute, whose PII discipline
    // is covered by AgeGateScreenTest).
    @Test
    fun errorState_rendersNoGooglePii() {
        installKoin(SignInOutcome.Banned(suspendedUntil = null))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            onNodeWithText("test@example.com", substring = true).assertDoesNotExist()
            onNodeWithText("Test User", substring = true).assertDoesNotExist()
        }
    }

    // content-moderation-appeal + appeal-sign-in-ban-distinction (mobile-appeal "Sign-in banned-state
    // appeal entry") — on a SUSPENSION (non-null suspended_until) the suspension copy + the "Ajukan
    // banding" entry are shown AND tapping the entry invokes onOpenAppeal. The entry gate reads the
    // VM-computed showAppealEntry, so this composes the real screen rather than relying on SignInUiStateTest.
    @Test
    fun suspensionOutcome_showsSuspendedCopyAndAppealEntry_andTapInvokesOnOpenAppeal() {
        installKoin(SignInOutcome.Banned(Instant.parse("2026-07-03T00:00:00Z")))
        var appealTaps = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SignInScreen(onSignedIn = {}, onNoAccount = {}, onOpenAppeal = { appealTaps++ })
                    }
                }
            }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            // Suspension copy (not the permanent-ban copy).
            onNodeWithText(ERR_SUSPENDED).assertExists()
            onNodeWithText(ERR_BANNED).assertDoesNotExist()
            onNodeWithText(APPEAL_ENTRY).assertExists()
            onNodeWithText(APPEAL_ENTRY).performClick()
            waitForIdle()
            assertEquals(1, appealTaps, "tapping the appeal entry opens the appeal screen")
        }
    }

    // mobile-permanent-ban-appeal (#503, mobile-appeal "Permanent ban surfaces the appeal entry") — a PERMANENT
    // ban (null suspended_until) shows the permanent-ban copy (not the suspension copy) AND the "Ajukan
    // banding" entry, and tapping the entry invokes onOpenAppeal.
    @Test
    fun permanentBanOutcome_showsPermanentCopyAndAppealEntry_andTapInvokesOnOpenAppeal() {
        installKoin(SignInOutcome.Banned(suspendedUntil = null))
        var appealTaps = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SignInScreen(onSignedIn = {}, onNoAccount = {}, onOpenAppeal = { appealTaps++ })
                    }
                }
            }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            onNodeWithText(ERR_BANNED).assertExists()
            onNodeWithText(ERR_SUSPENDED).assertDoesNotExist()
            onNodeWithText(APPEAL_ENTRY).assertExists()
            onNodeWithText(APPEAL_ENTRY).performClick()
            waitForIdle()
            assertEquals(1, appealTaps, "tapping the appeal entry opens the appeal screen")
        }
    }

    // Negative guard — a non-banned (un-actioned) outcome shows NO appeal entry. The CTA is tapped so the
    // Cancelled outcome is actually held (a non-null outcome), which is what the `is Banned` gate must reject.
    @Test
    fun nonBannedOutcome_hidesAppealEntry() {
        installKoin(SignInOutcome.Cancelled)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            onNodeWithText(APPEAL_ENTRY).assertDoesNotExist()
        }
    }

    // mobile-faq: reachable for someone who cannot sign in, and back returns here, however often it is tapped.
    @Test
    fun faqLink_opensTheFaq_andBackReturns() {
        installKoin(SignInOutcome.Cancelled)
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(GuestHomeRoute, SignInRoute, onBackStack = { backStack = it }) } }
            val open = onNodeWithText(FAQ).performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                open()
                open()
            }
            waitForIdle()
            assertEquals(listOf(GuestHomeRoute, SignInRoute, FaqRoute), backStack.toList())
            onNodeWithText("Kapan kuota harian reset?").assertExists()
            val back = onNodeWithContentDescription("Kembali").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                back()
                back()
            }
            waitForIdle()
            assertEquals(listOf<NavKey>(GuestHomeRoute, SignInRoute), backStack.toList())
            onNodeWithText(CTA_GOOGLE).assertExists()
        }
    }

    // The sign-in result navigates only while this screen is on top, so nothing may cover it meanwhile.
    @Test
    fun faqLink_isDisabledDuringASignIn() {
        installKoin(SignInOutcome.Cancelled)
        fake.gate = CompletableDeferred()
        var opened = 0
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}, onOpenFaq = { opened++ }) } }
            }
            onNodeWithText(CTA_GOOGLE).performClick()
            waitUntil(timeoutMillis = 5_000) { fake.signInInvocationCount == 1 }
            onNodeWithText(FAQ).assertIsNotEnabled().performClick()
            assertEquals(0, opened)
            fake.gate!!.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(FAQ) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(FAQ).performClick()
            assertEquals(1, opened)
        }
    }

    // Popping this screen takes the arrow away while it is still fading out.
    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun contentStaysInPlace_whenTheBackArrowGoesAway() {
        installKoin(SignInOutcome.Cancelled)
        var back by mutableStateOf<(() -> Unit)?>({})
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}, onBack = back) } } }
            val before = onNodeWithText(CTA_GOOGLE).fetchSemanticsNode().positionInRoot
            back = null
            waitForIdle()
            onNodeWithContentDescription("Kembali").assertDoesNotExist()
            assertEquals(before, onNodeWithText(CTA_GOOGLE).fetchSemanticsNode().positionInRoot)
        }
    }

    @Test
    @Config(qualifiers = "w568dp-h320dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun faqLink_isReachableOnASmallLandscapeScreenWithLargeText() {
        installKoin(SignInOutcome.Cancelled, involuntary = true)
        var opened = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}, onOpenFaq = { opened++ }, onBack = {}) }
                    }
                }
            }
            onNodeWithText(SESSION_EXPIRED).assertExists()
            val content = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
            val overflow = content.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
            assertTrue(overflow > 0f, "the content must be taller than the screen, or this test proves nothing")
            val back = onNodeWithContentDescription("Kembali").fetchSemanticsNode()
            assertTrue(content.positionInRoot.y >= back.positionInRoot.y + back.size.height, "text scrolls under the back arrow")
            val link = onNodeWithText(FAQ).performScrollTo().fetchSemanticsNode()
            assertTrue(link.positionInRoot.y + link.size.height <= onRoot().fetchSemanticsNode().size.height, "the link is cut off")
            onNodeWithText(FAQ).performClick()
            assertEquals(1, opened)
        }
    }

    // A 411 x 914 dp phone without its 24 dp status bar and 24 dp gesture area, which Robolectric does not draw.
    @Test
    @Config(qualifiers = "w411dp-h866dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun logoInTheBar_headlineAbove_buttonsAtTheBottom_andAnErrorBetweenThem() {
        installKoin(SignInOutcome.NetworkError)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { SignInScreen(onSignedIn = {}, onNoAccount = {}) } } }
            val screen = onRoot().getUnclippedBoundsInRoot()
            assertTrue(onNodeWithContentDescription("NearYouID").getUnclippedBoundsInRoot().bottom <= 48.dp)
            val headline = onNodeWithText(HEADLINE).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            val cta = onNodeWithText(CTA_GOOGLE).getUnclippedBoundsInRoot()
            val text = headline.getUnclippedBoundsInRoot()
            assertTrue(text.top >= 48.dp && text.bottom <= cta.top, "$text, then $cta")
            assertEquals(28f, text.left.value, 1f)
            val faq = onNodeWithText(FAQ).getUnclippedBoundsInRoot()
            assertEquals(12f, (screen.bottom - faq.bottom).value, 1f, "$faq on $screen")
            val page = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
            assertEquals(0f, page.config[SemanticsProperties.VerticalScrollAxisRange].maxValue())

            onNodeWithText(CTA_GOOGLE).performClick()
            waitForIdle()
            val error = onNodeWithText(ERR_NETWORK).getUnclippedBoundsInRoot()
            val retry = onNodeWithText(CTA_RETRY).getUnclippedBoundsInRoot()
            assertTrue(error.top >= headline.getUnclippedBoundsInRoot().bottom && error.bottom <= retry.top, "$error, then $retry")
            assertEquals(cta, retry, "the button stays where it was")
        }
    }
}
