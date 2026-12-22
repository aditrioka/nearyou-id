package id.nearyou.app.screens.post

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.billing.confirmedPremiumSession
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.image.FakeImagePicker
import id.nearyou.app.image.FakeImageUploadRepository
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.ImageUploader
import id.nearyou.app.infra.revenuecat.OfferingsResult
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.post.CreatePostFlow
import id.nearyou.app.post.CreatePostRepository
import id.nearyou.app.post.FakeCreatePostFlow
import id.nearyou.app.post.PostCreationApiClient
import id.nearyou.app.post.PostCreationOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.paywall.FakePurchaseController
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.screens.routing.PaywallRoute
import id.nearyou.app.screens.routing.PostCreationRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.timeline.StubLocationProvider
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_PREMIUM_TAG
import id.nearyou.app.ui.components.DAILY_CAP_DIALOG_TAG
import id.nearyou.app.ui.components.PREMIUM_ACTIVATING_DIALOG_CLOSE_TAG
import id.nearyou.app.ui.components.PREMIUM_ACTIVATING_DIALOG_TAG
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_post
import id.nearyou.resources.generated.resources.post_create_content_placeholder
import id.nearyou.resources.generated.resources.post_create_error_empty
import id.nearyou.resources.generated.resources.post_create_error_location
import id.nearyou.resources.generated.resources.post_create_error_moderated
import id.nearyou.resources.generated.resources.post_create_error_too_long
import id.nearyou.resources.generated.resources.post_create_loading
import id.nearyou.resources.generated.resources.post_create_location_unavailable
import id.nearyou.resources.generated.resources.post_create_title
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.jetbrains.compose.resources.stringResource
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Canonical Bahasa Indonesia copy (byte-identical to shared/resources strings.xml) — pins the
// composer copy alongside the render assertions.
private const val TITLE = "Buat postingan"
private const val PLACEHOLDER = "Apa yang sedang terjadi di sekitarmu?"
private const val COUNTER_ZERO = "0/280"
private const val CTA_POST = "Posting"
private const val LOADING = "Sedang memposting…"
private const val ERR_EMPTY = "Postingan tidak boleh kosong."
private const val ERR_TOO_LONG = "Postingan maksimal 280 karakter."
private const val ERR_LOCATION = "Lokasi kamu di luar jangkauan layanan."
private const val ERR_MODERATED = "Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."
private const val LOC_UNAVAILABLE = "Aktifkan lokasi untuk membuat postingan."
private const val OPEN_SETTINGS = "Buka Pengaturan"
private const val POSITION_UNAVAILABLE = "Lokasi kamu belum ditemukan. Pastikan lokasi di HP kamu aktif, lalu coba lagi."
private const val ERR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
private const val RETRY = "Coba lagi"
private const val CLOSE_CD = "Tutup" // cta_close — the shared app-bar ✕ (#623)

// cap-upsell-parity: post_create_cap_upsell with the cap dialog's 1140s countdown ("19 mnt").
private const val POST_CAP_19M =
    "Kamu sudah membuat 10 postingan hari ini. Upgrade ke Premium untuk posting tanpa batas, atau tunggu reset dalam 19 mnt."

// mobile-mockup-visual-conformance (mockup frame 6): the static chip label + privacy note.
private const val LOCATION_CHIP = "Lokasi saat ini"
private const val PRIVACY_NOTE = "Lokasi kamu disamarkan sebelum tampil ke pengguna lain"

// image-attached-posts: the attach affordance label.
private const val ATTACH_IMAGE = "Tambah gambar"

// A 201 create body that ECHOES the author's actual coordinate — the minimal CreatedPostDto reads
// only `id`, so neither -6.21 nor 106.85 must ever reach the rendered tree (PII discipline).
private const val ECHO_COORD_201_BODY =
    """{"id":"p1","content":"halo","latitude":-6.21,"longitude":106.85,""" +
        """"distance_m":null,"created_at":"2026-06-04T00:00:00Z"}"""

/**
 * Render + interaction coverage of `PostCreationScreen` via the Robolectric-backed CMP UI runner
 * (task 7.3), migrated off Voyager. The composer is composed directly with a recording `onPostCreated`
 * callback (the Nav3 pop is `backStack.removeLastOrNull()`, wired by `appEntryProvider`; the screen's
 * contract is "Success → invoke onPostCreated", which the recording callback asserts — the spec § "Success
 * pops back to the home surface" explicitly allows a recording pop callback). The outcome→state
 * projection is covered purely by `PostCreationUiStateTest`; this suite verifies the composable renders
 * the canonical strings for the initial / loading / success / per-error states, that typing drives the
 * CTA-enable gate, that the LocationUnavailable settings CTA invokes `openAppSettings()`, that success
 * invokes the pop, and that NO coordinate / id leaks into the rendered tree (PII discipline).
 *
 * `@Suppress("DEPRECATION")` + `KoinContext`: see `SignInScreenTest` for why this is retained for the
 * multi-test JVM startKoin/stopKoin cycle.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class PostCreationScreenTest {
    private lateinit var fakeController: FakeLocationPermissionController

    /**
     * Installs the composer's full Koin graph. The image-attach deps default to a Premium viewer + a
     * no-image FakeImagePicker + a success FakeImageUploadRepository (the gating/render tests don't exercise
     * the upload path); tests that exercise gating pass an explicit [isPremium] / [imagePicker].
     */
    private fun installKoin(
        flow: CreatePostFlow,
        isPremium: Boolean = true,
        imagePicker: ImagePicker = FakeImagePicker(),
        uploader: ImageUploader = FakeImageUploadRepository(),
        // #517: bind a session whose purchase is confirmed (the webhook-lag window).
        confirmedPurchase: Boolean = false,
        // #574: a failed on-entry self read leaves the composer with no self avatar.
        selfReadFails: Boolean = false,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        fakeController = FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
        val profile =
            FakeProfileFlow.sampleProfile(userId = "self-id", isSelf = true).copy(isPremium = isPremium)
        startKoin {
            modules(
                module {
                    single { flow }
                    single<LocationPermissionController> { fakeController }
                    single { imagePicker }
                    single { uploader }
                    single<ProfileFlow> {
                        FakeProfileFlow(profileOutcome = if (selfReadFails) ProfileOutcome.NetworkError else ProfileOutcome.Loaded(profile))
                    }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
                    single { SelfProfileCache() }
                    // The host-push test navigates onward to PaywallRoute (Unconfigured fail-soft state).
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

    @Test
    fun initialRender_showsTitlePlaceholderZeroCounterDisabledCta() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithText(TITLE).assertExists()
            onNodeWithText(PLACEHOLDER).assertExists()
            onNodeWithText(COUNTER_ZERO).assertExists()
            onNodeWithText(CTA_POST).assertIsNotEnabled()
        }
    }

    // mobile-mockup-visual-conformance § "Location chip and privacy note are rendered with static
    // copy only" + § "Counter renders in the bottom composer bar"; image-attached-posts § "A Premium
    // image-attach affordance is rendered" (REPLACES the prior no-attachment-toolbar negative guard).
    @Test
    fun chipAndPrivacyNote_renderStaticCopy_counterInBottomBar_imageAttachAffordancePresent() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            // The attach affordance appears once the on-entry Premium gate resolves — wait for it.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_ATTACH_IMAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            // Chip + note render the static catalog copy (no coordinate/city — the only location
            // strings on screen are these two fixed values).
            onNodeWithText(LOCATION_CHIP).assertExists()
            onNodeWithText(PRIVACY_NOTE).assertExists()
            // Counter sits in the bottom composer bar — below the privacy note, the LAST content
            // element (strictly stronger than the spec's below-the-field clause: the pre-change
            // layout, counter directly under the field, fails this; AppShellScreenTest bounds idiom).
            val noteBottom = onNodeWithText(PRIVACY_NOTE).getUnclippedBoundsInRoot().bottom
            val counterTop = onNodeWithText(COUNTER_ZERO).getUnclippedBoundsInRoot().top
            assertTrue(
                counterTop >= noteBottom,
                "the counter must sit in the bottom composer bar, below the privacy note " +
                    "(counterTop=$counterTop, noteBottom=$noteBottom)",
            )
            // image-attached-posts: the composer now SURFACES the image-attach affordance (the activated
            // mockup frame 6 image button) — its label + the test-tagged trigger are present.
            onNodeWithTag(POST_ATTACH_IMAGE_TAG).assertExists()
            onNodeWithText(ATTACH_IMAGE).assertExists()
        }
    }

    @Test
    fun typingValidContent_enablesCta_andUpdatesCounter() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText("4/280").assertExists()
            onNodeWithText(CTA_POST).assertIsEnabled()
        }
    }

    @Test
    fun typing281CodePoints_disablesCta() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("a".repeat(281))
            onNodeWithText("281/280").assertExists()
            onNodeWithText(CTA_POST).assertIsNotEnabled()
        }
    }

    @Test
    fun loadingState_showsLoadingCopyAndDisabledCta() {
        installKoin(FakeCreatePostFlow(suspendForever = true))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithText(LOADING).assertExists()
            onNodeWithText(LOADING).assertIsNotEnabled()
            onNodeWithTag(POST_SUBMIT_TAG).assertIsNotEnabled() // the app-bar CTA itself is the loading control
            onNodeWithTag(POST_CONTENT_FIELD_TAG).assertIsNotEnabled()
        }
    }

    // #574 (mockup frame 6): the full-screen-dialog app bar — the shared ✕ closes, "Posting" lives in the bar.
    @Test
    fun closeTap_invokesOnClose_andNeverTheSuccessPop() {
        var closed = 0
        var created = 0
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { PostCreationScreen(onClose = { closed++ }, onPostCreated = { created++ }) } }
            }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("draf")
            onNodeWithContentDescription(CLOSE_CD).assertExists()
            onNodeWithTag(POST_CREATE_CLOSE_TAG).performClick()
            waitForIdle()
            assertEquals(1, closed, "the ✕ invokes onClose once")
            assertEquals(0, created, "closing is not a successful post (no feed-reload signal)")
        }
    }

    @Test
    fun postingCta_sitsInTheAppBarAboveTheField_disabledUntilValid() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            val ctaBottom = onNodeWithTag(POST_SUBMIT_TAG).getUnclippedBoundsInRoot().bottom
            val fieldTop = onNodeWithTag(POST_CONTENT_FIELD_TAG).getUnclippedBoundsInRoot().top
            assertTrue(ctaBottom <= fieldTop, "the CTA sits in the app bar above the field (ctaBottom=$ctaBottom, fieldTop=$fieldTop)")
            onNodeWithTag(POST_SUBMIT_TAG).assertIsNotEnabled()
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("   ")
            onNodeWithTag(POST_SUBMIT_TAG).assertIsNotEnabled() // blank is never postable
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithTag(POST_SUBMIT_TAG).assertIsEnabled()
        }
    }

    @Test
    fun selfAvatar_leadsTheField_withTheViewersInitials() {
        installKoin(FakeCreatePostFlow())
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CREATE_AVATAR_TAG).fetchSemanticsNodes().isNotEmpty() }
            val avatar = onNodeWithTag(POST_CREATE_AVATAR_TAG).getUnclippedBoundsInRoot()
            val field = onNodeWithTag(POST_CONTENT_FIELD_TAG).getUnclippedBoundsInRoot()
            assertTrue(avatar.right <= field.left, "the avatar leads the field (avatar.right=${avatar.right}, field.left=${field.left})")
            // Decorative: the initials ("RP" for "Raka Pratama") are cleared from the semantics tree.
            onNodeWithText("RP").assertDoesNotExist()
        }
    }

    @Test
    fun selfAvatar_isAbsent_whenTheSelfReadFails() {
        installKoin(FakeCreatePostFlow(), selfReadFails = true)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            // The failed read resolves the gate to Free, which renders the attach affordance — then assert.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_ATTACH_IMAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithTag(POST_CREATE_AVATAR_TAG).assertCountEquals(0)
            onNodeWithTag(POST_CONTENT_FIELD_TAG).assertExists()
        }
    }

    @Test
    fun contentEmptyOutcome_showsEmptyBanner() = assertBanner(PostCreationOutcome.ContentEmpty, ERR_EMPTY)

    @Test
    fun contentTooLongOutcome_showsTooLongBanner() = assertBanner(PostCreationOutcome.ContentTooLong, ERR_TOO_LONG)

    @Test
    fun locationOutOfBoundsOutcome_showsLocationBanner() = assertBanner(PostCreationOutcome.LocationOutOfBounds, ERR_LOCATION)

    @Test
    fun contentRejectedOutcome_showsKeywordFreeModerationBanner() = assertBanner(PostCreationOutcome.ContentRejected, ERR_MODERATED)

    private fun assertBanner(
        outcome: PostCreationOutcome,
        expectedCopy: String,
    ) {
        installKoin(FakeCreatePostFlow(outcome = outcome))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithText(expectedCopy).assertExists()
        }
    }

    @Test
    fun locationUnavailableOutcome_showsBannerAndSettingsCta_thatInvokesOpenAppSettings() {
        installKoin(FakeCreatePostFlow(outcome = PostCreationOutcome.LocationUnavailable))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithText(LOC_UNAVAILABLE).assertExists()
            assertEquals(0, fakeController.openAppSettingsCount)
            onNodeWithText(OPEN_SETTINGS).performScrollTo().performClick()
            waitForIdle()
            assertEquals(1, fakeController.openAppSettingsCount, "Buka Pengaturan deep-links to settings")
        }
    }

    @Test
    fun positionUnavailableOutcome_showsItsOwnBannerAndRetry_notTheSettingsCta() {
        val fake = FakeCreatePostFlow(outcome = PostCreationOutcome.PositionUnavailable)
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithText(POSITION_UNAVAILABLE).assertExists()
            onNodeWithText(LOC_UNAVAILABLE).assertDoesNotExist()
            onNodeWithText(OPEN_SETTINGS).assertDoesNotExist()
            onNodeWithText(RETRY).performScrollTo().performClick()
            waitForIdle()
            assertEquals(2, fake.submitInvocationCount, "retry submits again")
            assertEquals("halo", fake.lastSubmittedContent, "with the typed content")
        }
    }

    @Test
    fun networkErrorOutcome_showsNetworkBannerAndRetry_thatReInvokesSubmit() {
        val fake = FakeCreatePostFlow(outcome = PostCreationOutcome.NetworkError)
        installKoin(fake)
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithText(ERR_NETWORK).assertExists()
            assertEquals(1, fake.submitInvocationCount)
            onNodeWithText(RETRY).performScrollTo().performClick()
            waitForIdle()
            assertEquals(2, fake.submitInvocationCount, "retry re-invokes submit")
        }
    }

    @Test
    fun success_invokesPopCallback_andRendersNoSuccessId() {
        var popped = 0
        installKoin(FakeCreatePostFlow(outcome = PostCreationOutcome.Success("SECRET-POST-ID-9999")))
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = { popped++ }) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            // Success → the composer invokes its pop callback (appEntryProvider wires it to
            // backStack.removeLastOrNull()).
            assertEquals(1, popped, "Success invokes the pop callback exactly once")
            // PII: the success post id is never rendered.
            onNodeWithText("SECRET-POST-ID-9999", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun success_doesNotRenderTheEchoedActualCoordinate() {
        // Drives the REAL repository over a MockEngine whose 201 echoes the author's actual
        // coordinate; the minimal CreatedPostDto reads only `id`, so the echo must never render.
        val captured = mutableListOf<String>()
        val mockHttp =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine =
                    MockEngine { request ->
                        captured.add(request.url.encodedPath)
                        respond(ECHO_COORD_201_BODY, HttpStatusCode.Created, headersOf("Content-Type", "application/json"))
                    },
                installLogging = false,
                nowMillis = { 0L },
            )
        val granted = FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED)
        val repository = CreatePostRepository(PostCreationApiClient(mockHttp), StubLocationProvider(), granted)
        val profile = FakeProfileFlow.sampleProfile(userId = "self-id", isSelf = true).copy(isPremium = true)
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single<CreatePostFlow> { repository }
                    single<LocationPermissionController> { granted }
                    // The composer's image-attach deps (the create path under test doesn't touch them).
                    single<ImagePicker> { FakeImagePicker() }
                    single<ImageUploader> { FakeImageUploadRepository() }
                    single<ProfileFlow> { FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(profile)) }
                    single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
                    single { SelfProfileCache() }
                },
            )
        }
        runComposeUiTest {
            var created = 0
            setContent { KoinContext { NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = { created++ }) } } }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            // Wait for the PROCESSED 201 (the Success effect), not just the captured request: otherwise the
            // negative asserts below can run before the response lands and pass vacuously. The submit resumes
            // on viewModelScope (Dispatchers.Main = Robolectric's paused main looper) after the MockEngine
            // round-trip, and waitUntil never runs that looper, so idle it on every poll (#607).
            waitUntil(timeoutMillis = 30_000) {
                shadowOf(Looper.getMainLooper()).idle()
                created >= 1
            }
            assertEquals(1, created, "Success invokes onPostCreated exactly once")
            assertEquals(listOf("/api/v1/posts"), captured.toList(), "the real create round-trip fired once")
            // The echoed actual coordinate must NEVER reach the rendered tree (CreatedPostDto reads only id).
            onNodeWithText("-6.21", substring = true).assertDoesNotExist()
            onNodeWithText("106.85", substring = true).assertDoesNotExist()
        }
    }

    // ---- image-attached-posts: the composer image-attach gate (Premium → picker; Free → upsell) ----

    @Test
    fun premiumViewer_tappingAttach_invokesThePicker() {
        val picker = FakeImagePicker()
        installKoin(FakeCreatePostFlow(), isPremium = true, imagePicker = picker)
        var activatedPremium = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}, onActivatePremium = { activatedPremium++ }) }
                }
            }
            // The affordance appears only once the on-entry Premium gate resolves — waiting for it makes the
            // subsequent tap deterministically dispatch the Premium branch (the ProfileScreenTest idiom for
            // VM async state).
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_ATTACH_IMAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_ATTACH_IMAGE_TAG).performScrollTo().performClick()
            waitForIdle()
            assertEquals(
                1,
                picker.pickInvocationCount,
                "a Premium viewer's attach invokes the OS picker (activatedPremium=$activatedPremium)",
            )
            assertEquals(0, activatedPremium, "a Premium viewer is NOT routed to the paywall")
        }
    }

    @Test
    fun freeViewer_tappingAttach_isUpsold_andPickerNotInvoked() {
        val picker = FakeImagePicker()
        installKoin(FakeCreatePostFlow(), isPremium = false, imagePicker = picker)
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}, onActivatePremium = { activated += it }) }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_ATTACH_IMAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_ATTACH_IMAGE_TAG).performScrollTo().performClick()
            waitForIdle()
            assertEquals(0, picker.pickInvocationCount, "a Free viewer's attach must NOT invoke the picker")
            assertEquals(listOf(PaywallEntry.IMAGE_ATTACH), activated, "a Free viewer is routed to the paywall as IMAGE_ATTACH")
        }
    }

    // #517: a buyer back from the IMAGE_ATTACH paywall whose tier still reads Free (the composer resolved it on
    // entry) taps attach again: the activating notice shows instead of a second trip to the paywall.
    @Test
    fun freeViewer_tappingAttach_afterConfirmedPurchase_showsActivatingNotice_notThePaywall() {
        val picker = FakeImagePicker()
        installKoin(FakeCreatePostFlow(), isPremium = false, imagePicker = picker, confirmedPurchase = true)
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme { PostCreationScreen(onClose = {}, onPostCreated = {}, onActivatePremium = { activated += it }) }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_ATTACH_IMAGE_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_ATTACH_IMAGE_TAG).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(PREMIUM_ACTIVATING_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(PREMIUM_ACTIVATING_DIALOG_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(PREMIUM_ACTIVATING_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, picker.pickInvocationCount, "the picker stays closed")
            assertEquals(emptyList(), activated, "a buyer is never sent to the paywall again")
        }
    }

    // ---- cap-upsell-parity: the Free 10/day post cap (429) → the shared frame-18 cap dialog ----

    @Test
    fun rateLimitedOutcome_showsPostCapDialog_noBanner_andKeepsTheDraft() {
        installKoin(FakeCreatePostFlow(outcome = PostCreationOutcome.RateLimited(retryAfterSeconds = 1_140)))
        val activated = mutableListOf<PaywallEntry>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostCreationScreen(
                            onClose = {},
                            onPostCreated = {},
                            onActivatePremium = { activated += it },
                        )
                    }
                }
            }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertExists()
            // The body renders ONCE — inside the dialog — so there is no parallel inline banner.
            onAllNodesWithText(POST_CAP_19M).assertCountEquals(1)
            onNodeWithTag(POST_CONTENT_FIELD_TAG).assertTextEquals("halo", includeEditableText = true)
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitForIdle()
            assertEquals(listOf(PaywallEntry.POST_CAP), activated, "the post cap names POST_CAP")
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun postCapDialog_tutupDismissesWithoutOpeningThePaywall() {
        installKoin(FakeCreatePostFlow(outcome = PostCreationOutcome.RateLimited(retryAfterSeconds = 1_140)))
        var activated = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        PostCreationScreen(
                            onClose = {},
                            onPostCreated = {},
                            onActivatePremium = { activated++ },
                        )
                    }
                }
            }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_CLOSE_TAG).performClick()
            waitForIdle()
            onNodeWithTag(DAILY_CAP_DIALOG_TAG).assertDoesNotExist()
            assertEquals(0, activated, "Tutup only dismisses")
        }
    }

    // The host-push half under the REAL appEntryProvider: the post cap CTA pushes PaywallRoute(POST_CAP).
    @Test
    fun postCapCta_underHost_pushesPaywallRoutePostCap() {
        installKoin(FakeCreatePostFlow(outcome = PostCreationOutcome.RateLimited(retryAfterSeconds = 1_140)))
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(PostCreationRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(POST_CONTENT_FIELD_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(POST_CONTENT_FIELD_TAG).performTextInput("halo")
            onNodeWithText(CTA_POST).performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(DAILY_CAP_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(DAILY_CAP_DIALOG_PREMIUM_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() is PaywallRoute }
            assertEquals(PaywallRoute(PaywallEntry.POST_CAP), backStack.last())
        }
    }

    @Test
    fun postStrings_haveExactCanonicalText() {
        var title = ""
        var placeholder = ""
        var ctaPost = ""
        var loading = ""
        var errEmpty = ""
        var errTooLong = ""
        var errLocation = ""
        var errModerated = ""
        var locUnavailable = ""
        runComposeUiTest {
            setContent {
                title = stringResource(Res.string.post_create_title)
                placeholder = stringResource(Res.string.post_create_content_placeholder)
                ctaPost = stringResource(Res.string.cta_post)
                loading = stringResource(Res.string.post_create_loading)
                errEmpty = stringResource(Res.string.post_create_error_empty)
                errTooLong = stringResource(Res.string.post_create_error_too_long)
                errLocation = stringResource(Res.string.post_create_error_location)
                errModerated = stringResource(Res.string.post_create_error_moderated)
                locUnavailable = stringResource(Res.string.post_create_location_unavailable)
            }
            waitForIdle()
        }
        assertEquals(TITLE, title)
        assertEquals(PLACEHOLDER, placeholder)
        assertEquals(CTA_POST, ctaPost)
        assertEquals(LOADING, loading)
        assertEquals(ERR_EMPTY, errEmpty)
        assertEquals(ERR_TOO_LONG, errTooLong)
        assertEquals(ERR_LOCATION, errLocation)
        // Docs-canonical (post-creation spec § Verdict.Reject) — keyword-free moderation copy.
        assertEquals(ERR_MODERATED, errModerated)
        assertEquals(LOC_UNAVAILABLE, locUnavailable)
    }
}
