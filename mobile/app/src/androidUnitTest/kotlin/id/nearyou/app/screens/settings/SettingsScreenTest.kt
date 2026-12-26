package id.nearyou.app.screens.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.TokenStore
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.billing.confirmedPremiumSession
import id.nearyou.app.data.accountdeletion.AccountDeletionFlow
import id.nearyou.app.data.accountdeletion.FakeAccountDeletionFlow
import id.nearyou.app.data.dataexport.DataExportFlow
import id.nearyou.app.data.dataexport.DataExportRequestOutcome
import id.nearyou.app.data.dataexport.DataExportStatusOutcome
import id.nearyou.app.data.dataexport.FakeDataExportFlow
import id.nearyou.app.data.profile.FakeProfileEditFlow
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.hidedistance.HideDistanceRepository
import id.nearyou.app.hidedistance.HideDistanceState
import id.nearyou.app.network.HttpClientFactory
import id.nearyou.app.privateprofile.PrivateProfileRepository
import id.nearyou.app.privateprofile.PrivateProfileState
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.push.NotificationContentPreference
import id.nearyou.app.readreceipts.DefaultReadReceiptsRepository
import id.nearyou.app.readreceipts.ReadReceiptsApiClient
import id.nearyou.app.readreceipts.ReadReceiptsRepository
import id.nearyou.app.screens.profileedit.editProfileSelf
import id.nearyou.app.screens.routing.AppealRoute
import id.nearyou.app.screens.routing.EditProfileRoute
import id.nearyou.app.screens.routing.FaqRoute
import id.nearyou.app.screens.routing.HomeRoute
import id.nearyou.app.screens.routing.SettingsRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.screens.username.selfProfile
import id.nearyou.app.theme.NearYouTheme
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.loadKoinModules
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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val TITLE = "Pengaturan"
private const val PRIVACY_DATA = "Privasi & data"
private const val BLOCKED = "Pengguna diblokir"
private const val PRIVATE_PROFILE = "Profil privat"
private const val PRIVATE_PROFILE_UPSELL = "Fitur Premium. Aktifkan Premium untuk profil privat."
private const val PRIVATE_PROFILE_ERROR = "Gagal memperbarui pengaturan. Coba lagi."
private const val HIDE_DISTANCE = "Sembunyikan jarak"
private const val HIDE_DISTANCE_UPSELL = "Fitur Premium. Aktifkan Premium untuk menyembunyikan jarak."
private const val ACTIVATING = "Pembelianmu berhasil dan Premium sedang diaktifkan. Coba lagi sebentar lagi ya." // premium_activating_body
private const val HIDE_DISTANCE_ERROR = "Gagal memperbarui pengaturan. Coba lagi."
private const val MANAGE_SUBSCRIPTION = "Kelola langganan"
private const val MANAGE_SUBSCRIPTION_SUB = "Kelola lewat Google Play" // settings_row_manage_subscription_sub
private const val DELETE_DIALOG_BODY = // delete_account_dialog_body
    "Akun kamu akan dijadwalkan untuk dihapus. Kamu punya 30 hari untuk memulihkannya sebelum akunmu dihapus permanen. " +
        "Selama masa tunggu kamu tetap bisa memakai aplikasi.\n\n" +
        "Langganan Premium tidak ikut berhenti. Kalau kamu berlangganan, batalkan sendiri di Google Play.\n\n" +
        "Postingan, balasan, dan chat lama tetap tersimpan tanpa namamu."
private const val GANTI_USERNAME = "Ganti username"
private const val COMING_SOON = "Segera hadir"
private const val EDIT_PROFILE_ROW = "Edit profil" // settings_row_edit_profile
private const val INVITE_FRIENDS = "Undang teman"
private const val FAQ_ROW = "Pertanyaan umum" // faq_title
private const val PAYWALL_CTA = "Aktifkan Premium" // cta_activate_premium — must NOT appear (no paywall divert)
private const val CHAT_PREVIEW = "Tampilkan preview pesan chat di notifikasi"
private const val READ_RECEIPTS = "Tanda dibaca" // settings_row_read_receipts
private const val READ_RECEIPTS_ERROR = "Gagal memperbarui pengaturan. Coba lagi." // settings_read_receipts_error
private const val USERNAME_SUB = "1× per 30 hari" // settings_row_change_username_sub
private const val USERNAME_COOLDOWN_14 = "Ganti username berikutnya tersedia dalam 14 hari." // username_cooldown_countdown(14)
private const val PREMIUM_PERK = "Fitur Premium" // settings_premium_perk_description (#614)
private const val PREMIUM_JOURNEY = "Perjalanan Premium"
private const val DELETE_ACCOUNT = "Hapus akun" // settings_row_delete_account
private const val USERNAME_RETAINED = "Username @dewi.kuliner tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium."

/**
 * chat-read-receipts: a MockEngine standing in for `GET`/`PATCH /api/v1/user/read-receipts`, behind the real
 * client + repository, so the screen tests see the wire. [patchGate] holds the PATCH in flight.
 */
private class ReadReceiptsServer(
    private val stored: Boolean = true,
    private val getStatus: HttpStatusCode = HttpStatusCode.OK,
    private val patchStatus: HttpStatusCode = HttpStatusCode.OK,
    private val patchGate: CompletableDeferred<Unit>? = null,
) {
    var gets = 0
    val patchBodies = mutableListOf<String>()

    val repository: ReadReceiptsRepository =
        DefaultReadReceiptsRepository(
            ReadReceiptsApiClient(
                HttpClientFactory.create(
                    installTimeouts = false,
                    apiBaseUrl = "http://test.local",
                    tokenStore = InMemoryTokenStore(),
                    sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                    engine =
                        MockEngine { request ->
                            val json = headersOf("Content-Type", "application/json")
                            if (request.method == HttpMethod.Patch) {
                                patchBodies += (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                                patchGate?.await()
                                respond("""{"readReceipts":${!stored}}""", patchStatus, json)
                            } else {
                                gets++
                                respond("""{"readReceipts":$stored}""", getStatus, json)
                            }
                        },
                    installLogging = false,
                    nowMillis = { 0L },
                ),
            ),
        )
}

/** The default binding: a failed seed, so the row stays disabled and draws no switch. */
private object UnseededReadReceipts : ReadReceiptsRepository {
    override suspend fun load(): Boolean? = null

    override suspend fun set(value: Boolean): Boolean = false
}

/**
 * A configurable [HideDistanceRepository] fake: seeds the toggle state, records write calls, and
 * optionally [writeGate]s the write so a single-flight double-tap can be exercised.
 */
private class FakeHideDistanceRepository(
    private val initial: HideDistanceState? = null,
    private val writeSucceeds: Boolean = true,
    private val writeGate: CompletableDeferred<Unit>? = null,
) : HideDistanceRepository {
    val setCalls = mutableListOf<Boolean>()

    override suspend fun loadState(): HideDistanceState? = initial

    override suspend fun setHideDistance(value: Boolean): Boolean {
        setCalls += value
        writeGate?.await()
        return writeSucceeds
    }
}

/**
 * A configurable [PrivateProfileRepository] fake: seeds the toggle state, records write calls, and
 * optionally [writeGate]s the write so a single-flight double-tap can be exercised (the first write
 * stays in-flight while the second tap is issued).
 */
private class FakePrivateProfileRepository(
    private val initial: PrivateProfileState? = null,
    private val writeSucceeds: Boolean = true,
    private val writeGate: CompletableDeferred<Unit>? = null,
) : PrivateProfileRepository {
    val setCalls = mutableListOf<Boolean>()

    override suspend fun loadState(): PrivateProfileState? = initial

    override suspend fun setPrivateProfile(value: Boolean): Boolean {
        setCalls += value
        writeGate?.await()
        return writeSucceeds
    }
}

/**
 * An in-memory [NotificationContentPreference] fake (mobile-notification-preview-toggle): seeds the
 * device-local chat-preview value and records writes — the toggle's ONLY persistence seam (no ApiClient
 * exists for it, so "no backend write" holds structurally in this Koin graph).
 */
private class FakeNotificationContentPreference(
    private var value: Boolean? = null,
) : NotificationContentPreference {
    val setCalls = mutableListOf<Boolean>()

    override suspend fun previewEnabled(): Boolean = value ?: false

    override suspend fun setPreviewEnabled(v: Boolean) {
        setCalls += v
        value = v
    }
}

private const val LOGOUT_ROW = "Keluar"
private const val LOGOUT_DIALOG_TITLE = "Keluar dari akun?"
private const val LOGOUT_CONFIRM = "Ya, keluar"
private const val LOGOUT_CANCEL = "Batal"

// mobile-data-export-entry — canonical Bahasa copy (byte-identical to shared/resources strings.xml).
private const val DATA_EXPORT = "Unduh Data Saya"
private const val DATA_EXPORT_DIALOG_TITLE = "Unduh data kamu?"

// data_export_dialog_body: the docs/03 § Data Export sentence, word for word. No email: the server stores no address.
private const val DATA_EXPORT_DIALOG_BODY =
    "Kami siapkan file datamu paling lama 7 hari, lalu mengabari lewat notifikasi di aplikasi. " +
        "Tautannya muncul di Pengaturan dan berlaku 24 jam. Kami tidak mengirim email."
private const val DATA_EXPORT_CONFIRM = "Ya, minta export"
private const val DATA_EXPORT_CANCEL = "Batal"
private const val DATA_EXPORT_IN_PROGRESS = "Sedang diproses"
private const val DATA_EXPORT_READY_OPEN = "Buka unduhan"
private const val DATA_EXPORT_EXPIRED = "Tautan kedaluwarsa. Minta ulang."

/** Records the address and then throws, as Android's handler does when no app can open it. */
private class RecordingUriHandler(private val opened: MutableList<String>) : UriHandler {
    override fun openUri(uri: String) {
        opened += uri
        throw IllegalArgumentException("Can't open $uri.")
    }
}

/**
 * Render coverage of `SettingsScreen` (mockup frame 16). Verifies the grouped section headers + app bar,
 * the backed rows navigate, a deferred row shows a non-trapping "Segera hadir" (no write/navigation), the
 * out-of-scope surfaces (account deletion / data export / suspension) are absent, and logout confirms →
 * wipes the token + routes (cancel does neither).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class SettingsScreenTest {
    private lateinit var tokenStore: InMemoryTokenStore
    private lateinit var dataExportFlow: FakeDataExportFlow
    private var selfProfileFlow: FakeProfileFlow? = null

    private fun installKoin(
        hideDistance: HideDistanceRepository = FakeHideDistanceRepository(),
        privateProfile: PrivateProfileRepository = FakePrivateProfileRepository(),
        dataExport: FakeDataExportFlow = FakeDataExportFlow(),
        chatPreview: NotificationContentPreference = FakeNotificationContentPreference(),
        readReceipts: ReadReceiptsRepository = UnseededReadReceipts,
        // #517: bind a session whose purchase is confirmed (the webhook-lag window).
        confirmedPurchase: Boolean = false,
        // #333/#335: the username entry's self read; null leaves the seam unbound (the fail-safe Open row).
        selfRead: ProfileOutcome? = null,
    ) {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        tokenStore = InMemoryTokenStore()
        dataExportFlow = dataExport
        selfProfileFlow = selfRead?.let { FakeProfileFlow(profileOutcome = it) }
        startKoin {
            modules(
                module {
                    single<TokenStore> { tokenStore }
                    // account-deletion-tombstone: SettingsScreen now resolves the deletion flow.
                    // Default fake → NotPending status (no banner), so the existing assertions hold.
                    single<AccountDeletionFlow> { FakeAccountDeletionFlow() }
                    // mobile-data-export-entry: SettingsScreen now resolves the data-export flow.
                    // Default fake → None status (no banner, requestable), so the existing assertions hold.
                    single<DataExportFlow> { dataExportFlow }
                    single<HideDistanceRepository> { hideDistance }
                    single<PrivateProfileRepository> { privateProfile }
                    // mobile-notification-preview-toggle: the device-local chat-preview preference.
                    single<NotificationContentPreference> { chatPreview }
                    single<ReadReceiptsRepository> { readReceipts }
                    if (confirmedPurchase) single<PremiumEntitlementSession> { confirmedPremiumSession() }
                    selfProfileFlow?.let { fake ->
                        single<ProfileFlow> { fake }
                        single<SelfUserIdProvider> { FakeSelfUserIdProvider() }
                    }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun rendersAppBarAndFourSectionHeaders() {
        installKoin()
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            onNodeWithText(TITLE).assertExists()
            onNodeWithText("Akun").assertExists()
            onNodeWithText("Premium").assertExists()
            onNodeWithText("Privasi").assertExists()
            onNodeWithText("Lainnya").assertExists()
        }
    }

    /** The style a text node was laid out with (M3 `Text` merges the resolved colour into it). */
    private fun SemanticsNodeInteraction.laidOutStyle(): TextStyle {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.first().layoutInput.style
    }

    /** Composes Settings and returns the theme's (primary, onSurface, error) colours. */
    private fun androidx.compose.ui.test.ComposeUiTest.settingsWithThemeColors(): Triple<Color, Color, Color> {
        var colors = Triple(Color.Unspecified, Color.Unspecified, Color.Unspecified)
        setContent {
            KoinContext {
                NearYouTheme {
                    val scheme = MaterialTheme.colorScheme
                    colors = Triple(scheme.primary, scheme.onSurface, scheme.error)
                    SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {})
                }
            }
        }
        waitForIdle()
        return colors
    }

    @Test
    fun sectionHeaders_arePrimaryBoldHeadings_rowTitlesSemibold() {
        // Mockup frame 16: headers bold in the primary colour; row titles semibold (#614).
        installKoin()
        runComposeUiTest {
            val (primary, onSurface, _) = settingsWithThemeColors()
            for (header in listOf("Akun", "Premium", "Privasi", "Lainnya")) {
                val style = onNodeWithText(header).laidOutStyle()
                assertEquals(primary, style.color, "$header is drawn in the primary colour")
                assertEquals(FontWeight.Bold, style.fontWeight, "$header is bold")
                onNodeWithText(header).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            }
            for (title in listOf(EDIT_PROFILE_ROW, GANTI_USERNAME, HIDE_DISTANCE, PRIVACY_DATA, BLOCKED)) {
                val style = onNodeWithText(title, useUnmergedTree = true).laidOutStyle()
                assertEquals(FontWeight.SemiBold, style.fontWeight, "the $title row title is semibold")
                assertEquals(onSurface, style.color, "the $title row title keeps onSurface")
            }
        }
    }

    // A 411 x 914 dp phone without its 24 dp status bar and 24 dp gesture area, which Robolectric does not draw.
    @Test
    @Config(qualifiers = "w411dp-h866dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun twelveWholeRows_fitOnAPhone_andEachIsAtLeast48DpHigh() {
        installKoin(readReceipts = ReadReceiptsServer().repository)
        runComposeUiTest {
            settingsWithThemeColors()
            awaitSeeded()
            val screen = onRoot().getUnclippedBoundsInRoot()
            val back = onNodeWithContentDescription("Kembali").fetchSemanticsNode().id
            val rows =
                onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.id != back }.map {
                    with(density) { it.positionInRoot.y.toDp() to (it.positionInRoot.y + it.size.height).toDp() }
                }
            assertTrue(rows.all { (top, bottom) -> bottom - top >= 48.dp }, "$rows")
            val (editTop, editBottom) = rows.first()
            assertEquals(48.dp, editBottom - editTop, "a row without a subtitle")
            assertTrue(rows.count { (_, bottom) -> bottom <= screen.bottom } >= 12, "whole rows on $screen: $rows")

            // The line before "Keluar" keeps it apart; "Hapus akun" follows directly.
            onNodeWithText(DELETE_ACCOUNT).performScrollTo()
            val export = onNodeWithText(DATA_EXPORT, substring = true).getUnclippedBoundsInRoot()
            val logout = onNodeWithText(LOGOUT_ROW).getUnclippedBoundsInRoot()
            val delete = onNodeWithText(DELETE_ACCOUNT).getUnclippedBoundsInRoot()
            assertTrue(logout.top - export.bottom >= 4.dp, "$export, then $logout")
            assertEquals(logout.bottom, delete.top)
        }
    }

    @Test
    fun confirmingDeletion_bringsTheRestoreBannerIntoView_once() {
        // "Hapus akun" is the last row, the banner the first thing on the screen.
        installKoin()
        var shown by mutableStateOf(true)
        runComposeUiTest {
            setContent {
                val entry = rememberSaveableStateHolder()
                if (shown) {
                    entry.SaveableStateProvider("settings") {
                        KoinContext {
                            NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) }
                        }
                    }
                }
            }
            onNodeWithText(DELETE_ACCOUNT).performScrollTo()
            assertTrue(onNodeWithText("Akun").getUnclippedBoundsInRoot().top < 0.dp, "the top of the list is out of view")
            onNodeWithText(DELETE_ACCOUNT).performClick()
            onNodeWithText("Ya, hapus akun").performClick()
            waitForIdle()
            onNodeWithText("Akun dijadwalkan dihapus.", substring = true).assertIsDisplayed()
            onNodeWithText("Batalkan").assertIsDisplayed()

            // Back from another screen the list stands where the user left it.
            onNodeWithText(DELETE_ACCOUNT).performScrollTo()
            shown = false
            waitForIdle()
            shown = true
            waitForIdle()
            onNodeWithText(DELETE_ACCOUNT).assertIsDisplayed()
        }
    }

    @Test
    fun premiumPerkBadge_marksExactlyTheThreePremiumGatedRows() {
        // #614 / mockup frame 16: the ✦ badge follows "Ganti username", "Profil privat", "Sembunyikan jarak"
        // and no other row. It labels the feature, so a Free user (the default fakes) sees it too.
        installKoin()
        runComposeUiTest {
            settingsWithThemeColors()
            onAllNodesWithContentDescription(PREMIUM_PERK, useUnmergedTree = true).assertCountEquals(3)
            for (title in listOf(GANTI_USERNAME, PRIVATE_PROFILE, HIDE_DISTANCE)) {
                // The row's merged node carries the title and the badge's label together (TalkBack reads both).
                onNode(hasText(title, substring = true) and hasContentDescription(PREMIUM_PERK)).assertExists()
            }
            for (title in listOf(EDIT_PROFILE_ROW, PREMIUM_JOURNEY, MANAGE_SUBSCRIPTION, CHAT_PREVIEW, PRIVACY_DATA, BLOCKED)) {
                onNode(hasText(title, substring = true) and hasContentDescription(PREMIUM_PERK)).assertDoesNotExist()
            }
        }
    }

    @Test
    fun premiumPerkBadge_staysOnTheCooldownRow() {
        // The disabled cooldown row (#333) keeps its badge: the perk label does not depend on the row state.
        installKoin(selfRead = selfProfile(isPremium = true, usernameLastChangedAt = Clock.System.now() - 16.days))
        runComposeUiTest {
            settingsCountingUsernameOpens()
            awaitSelfRead()
            onNodeWithText(USERNAME_COOLDOWN_14, substring = true).assertExists()
            onNode(hasText(GANTI_USERNAME, substring = true) and hasContentDescription(PREMIUM_PERK)).assertExists()
            onAllNodesWithContentDescription(PREMIUM_PERK, useUnmergedTree = true).assertCountEquals(3)
        }
    }

    @Test
    fun switchRows_areOneLabelledToggleNodeEach() {
        // A toggle row is a single a11y stop: the row carries Role.Switch + the on/off state together with
        // its title, instead of a labelled row plus a separate unlabelled "Off, switch" node.
        installKoin(readReceipts = ReadReceiptsServer(stored = false).repository)
        runComposeUiTest {
            settingsWithThemeColors()
            awaitSeeded() // "Tanda dibaca" draws its switch only once seeded
            onAllNodes(isToggleable()).assertCountEquals(4)
            val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
            for (title in listOf(PRIVATE_PROFILE, HIDE_DISTANCE, CHAT_PREVIEW, READ_RECEIPTS)) {
                onNode(isToggleable() and switchRole and hasText(title, substring = true)).assertIsOff()
            }
        }
    }

    @Test
    fun destructiveRows_logoutAndDeleteAccount_useTheErrorColour() {
        // Mockup frame 16 draws "Keluar" in the error colour; the mobile-settings spec requires a
        // destructive-styled "Hapus Akun". Both titles render in colorScheme.error.
        installKoin()
        runComposeUiTest {
            val (_, onSurface, error) = settingsWithThemeColors()
            for (title in listOf(LOGOUT_ROW, DELETE_ACCOUNT)) {
                val style = onNodeWithText(title, useUnmergedTree = true).laidOutStyle()
                assertEquals(error, style.color, "the $title row is destructive-styled")
            }
            // The spec calls "Unduh Data Saya" non-destructive; it and an ordinary row keep onSurface.
            for (title in listOf(DATA_EXPORT, INVITE_FRIENDS)) {
                assertEquals(onSurface, onNodeWithText(title, useUnmergedTree = true).laidOutStyle().color, "$title is not destructive")
            }
        }
    }

    @Test
    fun backedRows_navigateToTheirDestinations() {
        installKoin()
        var blocked = 0
        var consent = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(onBack = {}, onOpenBlocked = { blocked++ }, onOpenConsent = { consent++ }, onLoggedOut = {})
                    }
                }
            }
            onNodeWithText(BLOCKED).performScrollTo().performClick()
            onNodeWithText(PRIVACY_DATA).performScrollTo().performClick()
            assertEquals(1, blocked)
            assertEquals(1, consent)
        }
    }

    // mobile-settings § "Each legal row opens its own page" and § "Without an app for the address the page stays".
    @Test
    fun legalRows_openTheTermsAndThePrivacyPolicy() {
        val hideDistance = FakeHideDistanceRepository()
        val privateProfile = FakePrivateProfileRepository()
        val export = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.Ready("2026-07-01T00:00:00Z", "https://r2.example/signed"))
        installKoin(hideDistance = hideDistance, privateProfile = privateProfile, dataExport = export)
        val opened = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalUriHandler provides RecordingUriHandler(opened)) {
                    KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
                }
            }
            waitUntil { onAllNodesWithText(DATA_EXPORT_READY_OPEN).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(DATA_EXPORT_READY_OPEN).performScrollTo().performClick()
            onNodeWithText("Ketentuan Layanan").performScrollTo().performClick()
            onNodeWithText("Kebijakan Privasi").performScrollTo().performClick()
            onNodeWithText("Ketentuan & kebijakan privasi").assertDoesNotExist()
        }
        assertEquals(
            listOf("https://r2.example/signed", "https://nearyou.id/ketentuan-layanan", "https://nearyou.id/kebijakan-privasi"),
            opened,
        )
        assertEquals(emptyList(), hideDistance.setCalls + privateProfile.setCalls)
        assertEquals(0, export.requestCount)
    }

    @Test
    fun undangTemanRow_pushesReferralRoute_forAFreeUser_withNoPaywallDivert() {
        // mobile-referral 4.3 / design D3 — the "Undang teman" row is open to ALL tiers. The default fake
        // (premium=false) represents a Free user; tapping the row fires onOpenReferral (a ReferralRoute
        // push), shows NO "Segera hadir" (it is a backed navigation, not a deferred stub), and surfaces
        // NO paywall CTA (the Settings-layer no-paywall-divert path).
        installKoin()
        var referral = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onOpenReferral = { referral++ },
                            onLoggedOut = {},
                        )
                    }
                }
            }
            onNodeWithText(INVITE_FRIENDS).performScrollTo().performClick()
            assertEquals(1, referral, "the Undang teman row pushes ReferralRoute")
            onNodeWithText(COMING_SOON).assertDoesNotExist()
            onNodeWithText(PAYWALL_CTA).assertDoesNotExist()
        }
    }

    /** Composes Settings with a counting "Ganti username" callback; returns the counter's reader. */
    private fun androidx.compose.ui.test.ComposeUiTest.settingsCountingUsernameOpens(lifecycleOwner: LifecycleOwner? = null): () -> Int {
        var opened = 0
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current)) {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenUsernameCustomization = { opened++ },
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onLoggedOut = {},
                        )
                    }
                }
            }
        }
        return { opened }
    }

    /** Negative assertions only mean something once the entry VM's self read has landed. */
    private fun androidx.compose.ui.test.ComposeUiTest.awaitSelfRead() {
        waitUntil { (selfProfileFlow?.loadCalls ?: 0) > 0 }
        waitForIdle()
    }

    @Test
    fun gantiUsernameRow_pushesUsernameRoute_outsideTheCooldown() {
        // No self-profile seam bound → the fail-safe Open entry: today's row, pushing the route (the screen
        // owns the Free/Premium gate) and showing no "Segera hadir".
        installKoin()
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().performClick()
            assertEquals(1, opened(), "the Ganti username row pushes UsernameCustomizationRoute")
            onNodeWithText(COMING_SOON).assertDoesNotExist()
            onNodeWithText(USERNAME_SUB, substring = true).assertExists()
        }
    }

    @Test
    fun gantiUsernameRow_pushesUsernameRoute_forAPremiumUserPastTheCooldown() {
        // A bound Premium read whose last change is 40 days old: the open row, enabled, pushing the route.
        installKoin(selfRead = selfProfile(isPremium = true, usernameLastChangedAt = Clock.System.now() - 40.days))
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            awaitSelfRead()
            onNodeWithText(USERNAME_SUB, substring = true).assertExists()
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().assertIsEnabled().performClick()
            assertEquals(1, opened())
        }
    }

    // The entry state re-reads on every ON_RESUME (docs/11 § 2.3): back from a successful change, the row is in
    // the cooldown. Drives a real LifecycleRegistry so LifecycleEventEffect(ON_RESUME) fires (ProfileScreenTest idiom).
    @Test
    fun gantiUsernameRow_reReadsOnResume_intoTheCooldown() {
        installKoin(selfRead = selfProfile(isPremium = true))
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        runComposeUiTest {
            settingsCountingUsernameOpens(owner)
            owner.registry.currentState = Lifecycle.State.RESUMED
            awaitSelfRead()
            onNodeWithText(USERNAME_SUB, substring = true).assertExists()
            val readsBefore = selfProfileFlow!!.loadCalls

            // The user changes their handle on the pushed username screen, then comes back.
            selfProfileFlow!!.profileOutcome = selfProfile(isPremium = true, usernameLastChangedAt = Clock.System.now() - 16.days)
            owner.registry.currentState = Lifecycle.State.CREATED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(USERNAME_COOLDOWN_14, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(readsBefore + 1, selfProfileFlow!!.loadCalls, "one re-read per resume")
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().assertIsNotEnabled()
        }
    }

    @Test
    fun gantiUsernameRow_isDisabledWithTheCountdown_insideTheCooldown() {
        // #333: Premium, changed 16 days ago → 14 days left; the row is disabled and pushes nothing.
        installKoin(selfRead = selfProfile(isPremium = true, usernameLastChangedAt = Clock.System.now() - 16.days))
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            waitUntil { onAllNodesWithText(USERNAME_COOLDOWN_14, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().assertIsNotEnabled().performClick()
            assertEquals(0, opened(), "a disabled row pushes nothing")
            onNodeWithText(USERNAME_SUB, substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun retainedBanner_showsForACustomizedFreeUser_andTheRowStillPushes() {
        // #335: a Free user who customized sees the docs/03 banner; the row still opens the route (its gate).
        installKoin(
            selfRead = selfProfile(username = "dewi.kuliner", isPremium = false, usernameLastChangedAt = Clock.System.now() - 90.days),
        )
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            waitUntil { onAllNodesWithText(USERNAME_RETAINED).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().performClick()
            assertEquals(1, opened())
        }
    }

    @Test
    fun noRetainedBanner_forAFreeUserWhoNeverCustomized() {
        installKoin(selfRead = selfProfile(isPremium = false))
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            awaitSelfRead()
            onAllNodesWithText("tetap milikmu", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
            onNodeWithText(USERNAME_SUB, substring = true).assertExists()
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().performClick()
            assertEquals(1, opened(), "the open row still pushes the route")
        }
    }

    @Test
    fun retainedBanner_hidesDuringTheWebhookLagWindow() {
        installKoin(
            confirmedPurchase = true,
            selfRead = selfProfile(username = "dewi.kuliner", isPremium = false, usernameLastChangedAt = Clock.System.now() - 90.days),
        )
        runComposeUiTest {
            settingsCountingUsernameOpens()
            awaitSelfRead()
            onAllNodesWithText("tetap milikmu", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
        }
    }

    @Test
    fun billingRetryUser_getsTheCooldownRow_andNoRetainedBanner() {
        // The self read's isPremium is premium_active only; the hide-distance read's premium also counts
        // premium_billing_retry, which can still change usernames — so no "aktifkan Premium" banner.
        installKoin(
            hideDistance = FakeHideDistanceRepository(initial = HideDistanceState(hideDistance = false, premium = true)),
            selfRead = selfProfile(username = "dewi.kuliner", isPremium = false, usernameLastChangedAt = Clock.System.now() - 16.days),
        )
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            waitUntil { onAllNodesWithText(USERNAME_COOLDOWN_14, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText("tetap milikmu", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().performClick()
            assertEquals(0, opened())
        }
    }

    @Test
    fun aFailedSelfRead_leavesTheDefaultRow() {
        installKoin(selfRead = ProfileOutcome.NetworkError)
        runComposeUiTest {
            val opened = settingsCountingUsernameOpens()
            awaitSelfRead()
            onAllNodesWithText("tetap milikmu", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
            onNodeWithText(GANTI_USERNAME, substring = true).performScrollTo().performClick()
            assertEquals(1, opened())
            onNodeWithText(USERNAME_SUB, substring = true).assertExists()
        }
    }

    @Test
    fun editProfilRow_pushesEditProfileRoute_withoutComingSoon() {
        installKoin()
        var opened = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenEditProfile = { opened++ },
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onLoggedOut = {},
                        )
                    }
                }
            }
            // The Akun "Edit profil" row is BACKED (profile-edit): it pushes EditProfileRoute, no "Segera hadir".
            onNodeWithText(EDIT_PROFILE_ROW).performScrollTo().performClick()
            assertEquals(1, opened, "the Edit profil row pushes EditProfileRoute")
            onNodeWithText(COMING_SOON).assertDoesNotExist()
        }
    }

    // The row's push under the REAL appEntryProvider (the callback test above cannot see a dropped wiring).
    @Test
    fun editProfilRow_underHost_appendsEditProfileRoute() {
        installKoin()
        loadKoinModules(
            module {
                single<ProfileEditFlow> { FakeProfileEditFlow() }
                single<ProfileFlow> { FakeProfileFlow(profileOutcome = editProfileSelf()) }
                single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-id") }
            },
        )
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, SettingsRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(EDIT_PROFILE_ROW).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(EDIT_PROFILE_ROW).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { backStack.last() == EditProfileRoute }
            assertEquals(listOf(HomeRoute, SettingsRoute, EditProfileRoute), backStack.toList())
        }
    }

    @Test
    fun faqRow_isNotAStub() {
        installKoin()
        var faq = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onOpenReferral = {},
                            onOpenFaq = { faq++ },
                            onLoggedOut = {},
                        )
                    }
                }
            }
            onNodeWithText(FAQ_ROW).performScrollTo().performClick()
            assertEquals(1, faq)
            onNodeWithText(COMING_SOON).assertDoesNotExist()
        }
    }

    @Test
    fun faqRow_underHost_opensTheFaqOnce_andBackReturnsToSettings() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(HomeRoute, SettingsRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FAQ_ROW).fetchSemanticsNodes().isNotEmpty() }
            val open = onNodeWithText(FAQ_ROW).performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                open()
                open()
            }
            waitForIdle()
            assertEquals(listOf(HomeRoute, SettingsRoute, FaqRoute), backStack.toList())
            onNodeWithText("Kapan kuota harian reset?").assertExists()

            val back = onNodeWithContentDescription("Kembali").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread {
                back()
                back()
            }
            waitForIdle()
            assertEquals(listOf<NavKey>(HomeRoute, SettingsRoute), backStack.toList())
            onNodeWithText(FAQ_ROW).assertExists()
        }
    }

    // The arrow stays pressable while the page slides away: without the guard, quick presses emptied the back stack and
    // closed the app. FaqRoute stands in for the pages below: it needs no server.
    @Test
    fun quickPressesOnTheBackArrow_leaveOnlySettings() {
        installKoin()
        lateinit var backStack: NavBackStack<NavKey>
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(AppealRoute, FaqRoute, SettingsRoute, onBackStack = { backStack = it }) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(FAQ_ROW).fetchSemanticsNodes().isNotEmpty() }
            val back = onNodeWithContentDescription("Kembali").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            runOnUiThread { repeat(4) { back() } }
            waitForIdle()
            assertEquals(listOf(AppealRoute, FaqRoute), backStack.toList())
        }
    }

    @Test
    fun deferredRow_showsComingSoon_andDoesNotNavigate() {
        installKoin()
        var blocked = 0
        var consent = 0
        var loggedOut = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenBlocked = { blocked++ },
                            onOpenConsent = { consent++ },
                            onLoggedOut = { loggedOut++ },
                        )
                    }
                }
            }
            // "Perjalanan Premium" is the only deferred row left.
            onNodeWithText(PREMIUM_JOURNEY).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(COMING_SOON).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(COMING_SOON).assertExists()
            // A deferred row performs NO navigation and NO logout (and structurally no backend write).
            assertEquals(0, blocked)
            assertEquals(0, consent)
            assertEquals(0, loggedOut)
        }
    }

    // honest-settings-copy: the subtitle promised Google Play while the tap only said "Segera hadir" (#502).
    @Test
    fun manageSubscriptionRow_opensTheGooglePlaySubscriptionPage() {
        installKoin()
        val opened = mutableListOf<String>()
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        CompositionLocalProvider(LocalUriHandler provides RecordingUriHandler(opened)) {
                            SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {})
                        }
                    }
                }
            }
            onNodeWithText(MANAGE_SUBSCRIPTION_SUB).assertExists()
            onNodeWithText(MANAGE_SUBSCRIPTION).performScrollTo().performClick()
            waitForIdle()
            assertEquals(listOf("https://play.google.com/store/account/subscriptions"), opened)
            onNodeWithText(COMING_SOON).assertDoesNotExist()
            onNodeWithText(MANAGE_SUBSCRIPTION).assertExists() // the handler threw: the page is still there
        }
    }

    @Test
    fun deleteDialog_saysTheSubscriptionKeepsRunning() {
        installKoin()
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            onNodeWithText(DELETE_ACCOUNT).performScrollTo().performClick()
            onNodeWithText(DELETE_DIALOG_BODY).assert(hasScrollAction())
        }
    }

    @Test
    fun outOfScopeSurfaces_areAbsent() {
        installKoin()
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            // account-deletion-tombstone + mobile-data-export-entry: "Hapus akun" AND "Unduh Data Saya"
            // are now IN scope (each renders a real row); suspension stays out of scope (no dead control).
            onAllNodesWithText("Hapus akun", substring = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
            onAllNodesWithText("Unduh Data", substring = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
            onAllNodesWithText("suspensi", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
        }
    }

    @Test
    fun logout_confirm_wipesTokenAndRoutes() {
        installKoin()
        runBlocking { tokenStore.write(TokenPair("at", "rt", 1L)) }
        var loggedOut = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onLoggedOut = { loggedOut++ },
                        )
                    }
                }
            }
            onNodeWithText(LOGOUT_ROW).performScrollTo().performClick()
            onNodeWithText(LOGOUT_DIALOG_TITLE).assertExists()
            onNodeWithText(LOGOUT_CONFIRM).performClick()
            waitUntil { loggedOut == 1 }
            assertEquals(1, loggedOut)
            assertNull(runBlocking { tokenStore.read() }, "logout clears the token store")
        }
    }

    @Test
    fun logout_cancel_keepsSessionIntact() {
        installKoin()
        runBlocking { tokenStore.write(TokenPair("at", "rt", 1L)) }
        var loggedOut = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(
                            onBack = {},
                            onOpenBlocked = {},
                            onOpenConsent = {},
                            onLoggedOut = { loggedOut++ },
                        )
                    }
                }
            }
            onNodeWithText(LOGOUT_ROW).performScrollTo().performClick()
            onNodeWithText(LOGOUT_CANCEL).performClick()
            assertEquals(0, loggedOut)
            assertEquals("at", runBlocking { tokenStore.read() }?.accessToken, "cancel leaves the session intact")
        }
    }

    @Test
    fun hideDistance_premiumToggle_issuesSingleWrite() {
        val fake = FakeHideDistanceRepository(initial = HideDistanceState(hideDistance = false, premium = true))
        installKoin(fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the init GET (loadState) settle so premium=true before the tap
            onNodeWithText(HIDE_DISTANCE).performScrollTo().performClick()
            waitUntil { fake.setCalls.isNotEmpty() }
            assertEquals(listOf(true), fake.setCalls)
        }
    }

    @Test
    fun hideDistance_freeToggle_showsUpsell_andWritesNothing() {
        val fake = FakeHideDistanceRepository(initial = HideDistanceState(hideDistance = false, premium = false))
        installKoin(fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(HIDE_DISTANCE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(HIDE_DISTANCE_UPSELL).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(HIDE_DISTANCE_UPSELL).assertExists()
            assertEquals(emptyList(), fake.setCalls) // a Free caller issues NO write
        }
    }

    // #517: a buyer whose server tier still reads Free gets the activating notice, not "Aktifkan Premium untuk…".
    @Test
    fun hideDistance_freeToggle_afterConfirmedPurchase_showsActivatingNotice_andWritesNothing() {
        val fake = FakeHideDistanceRepository(initial = HideDistanceState(hideDistance = false, premium = false))
        installKoin(hideDistance = fake, confirmedPurchase = true)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(HIDE_DISTANCE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(ACTIVATING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(HIDE_DISTANCE_UPSELL).assertDoesNotExist()
            assertEquals(emptyList(), fake.setCalls) // still no write: the server tier has not flipped yet
        }
    }

    @Test
    fun hideDistance_failedWrite_surfacesErrorAndAttemptedOnce() {
        val fake =
            FakeHideDistanceRepository(
                initial = HideDistanceState(hideDistance = false, premium = true),
                writeSucceeds = false,
            )
        installKoin(fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(HIDE_DISTANCE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(HIDE_DISTANCE_ERROR).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(HIDE_DISTANCE_ERROR).assertExists() // the toggle reverts; the error is the observable signal
            assertEquals(listOf(true), fake.setCalls)
        }
    }

    @Test
    fun hideDistance_rapidDoubleTap_issuesAtMostOneInFlightWrite() {
        // Mirrors the private-profile double-tap test: the synchronous single-flight guard (set
        // before launch) was applied to BOTH privacy toggles — this covers the hide-distance sibling.
        val gate = CompletableDeferred<Unit>()
        val fake =
            FakeHideDistanceRepository(
                initial = HideDistanceState(hideDistance = false, premium = true),
                writeGate = gate,
            )
        installKoin(fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(HIDE_DISTANCE).performScrollTo().performClick()
            onNodeWithText(HIDE_DISTANCE).performClick() // rapid second tap while the first write is in-flight
            gate.complete(Unit)
            waitUntil { fake.setCalls.isNotEmpty() }
            assertEquals(listOf(true), fake.setCalls, "a rapid double-tap issues AT MOST one in-flight PATCH")
        }
    }

    @Test
    fun chatPreview_toggle_persistsLocally_andIssuesNoBackendWrite() {
        // mobile-notification-preview-toggle: the row is all-tiers + device-local. The preference fake is
        // the ONLY seam it can write; the two backend-backed toggles' fakes double as the no-outbound-
        // request assertion (this Koin graph has no other network seam the row could reach).
        val preference = FakeNotificationContentPreference()
        val hideDistanceFake = FakeHideDistanceRepository()
        val privateProfileFake = FakePrivateProfileRepository()
        installKoin(hideDistance = hideDistanceFake, privateProfile = privateProfileFake, chatPreview = preference)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the seed read settle (unset → OFF, the private default)
            onNodeWithText(CHAT_PREVIEW).performScrollTo().performClick()
            waitUntil { preference.setCalls.isNotEmpty() }
            assertEquals(listOf(true), preference.setCalls)
            assertEquals(emptyList(), hideDistanceFake.setCalls) // no backend write, either seam
            assertEquals(emptyList(), privateProfileFake.setCalls)
            onNodeWithText(COMING_SOON).assertDoesNotExist() // a BACKED row, not a deferred stub
            onNodeWithText(PAYWALL_CTA).assertDoesNotExist() // not Premium-gated: no upsell for any tier
        }
    }

    @Test
    fun chatPreview_seedsFromStoredPreference() {
        // Seeded ON: the row's first activation requests the INVERSE (false) — proving the rendered
        // switch reflected the stored true (the row's onClick sends !checked).
        val preference = FakeNotificationContentPreference(value = true)
        installKoin(chatPreview = preference)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the seed read settle
            onNodeWithText(CHAT_PREVIEW).performScrollTo().performClick()
            waitUntil { preference.setCalls.isNotEmpty() }
            assertEquals(listOf(false), preference.setCalls, "a seeded-ON row toggles OFF on first tap")
        }
    }

    @Test
    fun privateProfile_premiumToggle_issuesSingleWrite() {
        val fake = FakePrivateProfileRepository(initial = PrivateProfileState(privateProfile = false, premium = true))
        installKoin(privateProfile = fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the init GET (loadState) settle so premium=true before the tap
            onNodeWithText(PRIVATE_PROFILE).performScrollTo().performClick()
            waitUntil { fake.setCalls.isNotEmpty() }
            assertEquals(listOf(true), fake.setCalls)
        }
    }

    @Test
    fun privateProfile_freeToggle_showsUpsell_andWritesNothing() {
        val fake = FakePrivateProfileRepository(initial = PrivateProfileState(privateProfile = false, premium = false))
        installKoin(privateProfile = fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(PRIVATE_PROFILE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(PRIVATE_PROFILE_UPSELL).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(PRIVATE_PROFILE_UPSELL).assertExists()
            assertEquals(emptyList(), fake.setCalls) // a Free caller issues NO write
        }
    }

    // #517: a buyer whose server tier still reads Free gets the activating notice, not "Aktifkan Premium untuk…".
    @Test
    fun privateProfile_freeToggle_afterConfirmedPurchase_showsActivatingNotice_andWritesNothing() {
        val fake = FakePrivateProfileRepository(initial = PrivateProfileState(privateProfile = false, premium = false))
        installKoin(privateProfile = fake, confirmedPurchase = true)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(PRIVATE_PROFILE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(ACTIVATING).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(PRIVATE_PROFILE_UPSELL).assertDoesNotExist()
            assertEquals(emptyList(), fake.setCalls) // still no write: the server tier has not flipped yet
        }
    }

    @Test
    fun privateProfile_failedWrite_surfacesErrorAndAttemptedOnce() {
        val fake =
            FakePrivateProfileRepository(
                initial = PrivateProfileState(privateProfile = false, premium = true),
                writeSucceeds = false,
            )
        installKoin(privateProfile = fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(PRIVATE_PROFILE).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(PRIVATE_PROFILE_ERROR).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(PRIVATE_PROFILE_ERROR).assertExists() // the toggle reverts; the error is the observable signal
            assertEquals(listOf(true), fake.setCalls)
        }
    }

    @Test
    fun privateProfile_rapidDoubleTap_issuesAtMostOneInFlightWrite() {
        // The write gate holds the first PATCH in-flight; the second tap must be swallowed by the
        // synchronous single-flight guard (mirrors the consent / hide-distance double-tap defense).
        val gate = CompletableDeferred<Unit>()
        val fake =
            FakePrivateProfileRepository(
                initial = PrivateProfileState(privateProfile = false, premium = true),
                writeGate = gate,
            )
        installKoin(privateProfile = fake)
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            onNodeWithText(PRIVATE_PROFILE).performScrollTo().performClick()
            onNodeWithText(PRIVATE_PROFILE).performClick() // rapid second tap while the first write is in-flight
            gate.complete(Unit)
            waitUntil { fake.setCalls.isNotEmpty() }
            assertEquals(listOf(true), fake.setCalls, "a rapid double-tap issues AT MOST one in-flight PATCH")
        }
    }

    @Test
    fun dataExport_rowOpensDialog_confirmRecordsPost() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.None))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the seed GET (fetchStatus → None) settle so the row is requestable
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertExists()
            onNodeWithText(DATA_EXPORT_DIALOG_BODY).assert(hasScrollAction())
            onNodeWithText(DATA_EXPORT_CONFIRM).performClick()
            waitUntil { dataExportFlow.requestCount == 1 }
            assertEquals(1, dataExportFlow.requestCount, "confirming the dialog issues exactly one POST")
        }
    }

    @Test
    fun dataExport_none_offersRequestAffordanceAndNoBanner() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.None))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle()
            // The request affordance (the row) is offered AND no ready banner is shown for `none`.
            onNodeWithText(DATA_EXPORT).performScrollTo().assertExists()
            onNodeWithText(DATA_EXPORT_READY_OPEN).assertDoesNotExist()
        }
    }

    @Test
    fun dataExport_cancel_recordsNoPost() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.None))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the seed GET (fetchStatus → None) settle so the row is requestable
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertExists()
            onNodeWithText(DATA_EXPORT_CANCEL).performClick()
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertDoesNotExist()
            assertEquals(0, dataExportFlow.requestCount, "cancelling the dialog issues no POST")
        }
    }

    @Test
    fun dataExport_expired_allowsFreshRequest() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.Expired))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the seed GET (fetchStatus → Expired) settle
            // The expired note is shown AND the export is no longer single-active-locked: the row re-requests.
            onNodeWithText(DATA_EXPORT_EXPIRED).performScrollTo().assertExists()
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertExists()
        }
    }

    @Test
    fun dataExport_inProgress_showsSedangDiproses_andIsNotReIssuable() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.InProgress))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the init GET (fetchStatus → InProgress) settle
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            // The single-active row does NOT open the dialog and issues NO second POST.
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertDoesNotExist()
            onNodeWithText(DATA_EXPORT_IN_PROGRESS).assertExists()
            assertEquals(0, dataExportFlow.requestCount)
        }
    }

    @Test
    fun dataExport_ready_showsBannerWithDeadlineAndDownloadAffordance() {
        installKoin(
            dataExport =
                FakeDataExportFlow(
                    statusOutcome = DataExportStatusOutcome.Ready("2026-07-01T00:00:00Z", "https://r2.example/signed"),
                ),
        )
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitUntil { onAllNodesWithText("1 Jul 2026", substring = true).fetchSemanticsNodes().isNotEmpty() }
            // The banner references the download deadline (local date of downloadExpiresAt) ...
            onNodeWithText("1 Jul 2026", substring = true).assertExists()
            // ... and offers an in-app affordance to open the signed download.
            onNodeWithText(DATA_EXPORT_READY_OPEN).assertExists()
        }
    }

    @Test
    fun dataExport_failed_reRequestIssuesNewPost() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.Failed))
        runComposeUiTest {
            setContent {
                KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
            }
            waitForIdle() // let the init GET (fetchStatus → Failed) settle
            // A failed export is not single-active-locked: the row re-opens the dialog and re-requests.
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            onNodeWithText(DATA_EXPORT_DIALOG_TITLE).assertExists()
            onNodeWithText(DATA_EXPORT_CONFIRM).performClick()
            waitUntil { dataExportFlow.requestCount == 1 }
            assertEquals(1, dataExportFlow.requestCount)
        }
    }

    @Test
    fun dataExport_statusRead401_routesToSignIn() {
        installKoin(dataExport = FakeDataExportFlow(statusOutcome = DataExportStatusOutcome.Terminal401))
        var loggedOut = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = { loggedOut++ })
                    }
                }
            }
            // A 401 on the seed GET routes to sign-in; no status banner is rendered.
            waitUntil { loggedOut == 1 }
            assertEquals(1, loggedOut)
            onNodeWithText(DATA_EXPORT_READY_OPEN).assertDoesNotExist()
        }
    }

    @Test
    fun dataExport_requestPost401_routesToSignIn() {
        installKoin(
            dataExport =
                FakeDataExportFlow(
                    statusOutcome = DataExportStatusOutcome.None,
                    requestOutcome = DataExportRequestOutcome.Terminal401,
                ),
        )
        var loggedOut = 0
        runComposeUiTest {
            setContent {
                KoinContext {
                    NearYouTheme {
                        SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = { loggedOut++ })
                    }
                }
            }
            waitForIdle() // let the seed GET (fetchStatus → None) settle so the row is requestable
            onNodeWithText(DATA_EXPORT).performScrollTo().performClick()
            onNodeWithText(DATA_EXPORT_CONFIRM).performClick()
            waitUntil { loggedOut == 1 }
            assertEquals(1, loggedOut)
        }
    }

    // --- chat-read-receipts: the "Tanda dibaca" row ---

    private fun androidx.compose.ui.test.ComposeUiTest.openSettings() {
        setContent {
            KoinContext { NearYouTheme { SettingsScreen(onBack = {}, onOpenBlocked = {}, onOpenConsent = {}, onLoggedOut = {}) } }
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.readReceiptsRow() =
        onNode(isToggleable() and hasText(READ_RECEIPTS, substring = true))

    private fun androidx.compose.ui.test.ComposeUiTest.awaitSeeded() =
        waitUntil(timeoutMillis = 5_000) {
            onAllNodes(isToggleable() and hasText(READ_RECEIPTS, substring = true) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }

    @Test
    fun readReceipts_rowSeedsFromTheServer() {
        installKoin(readReceipts = ReadReceiptsServer(stored = false).repository)
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().assertIsEnabled().assertIsOff()
            onNodeWithText("Kalau dimatikan, kamu juga tidak melihat tanda dibaca orang lain").assertExists()
        }
    }

    @Test
    fun readReceipts_turningOffIssuesOnePatch() {
        val server = ReadReceiptsServer(stored = true)
        installKoin(readReceipts = server.repository)
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().assertIsOn().performClick()
            waitUntil(timeoutMillis = 5_000) { server.patchBodies.isNotEmpty() }
            waitForIdle()
            assertEquals(listOf("""{"readReceipts":false}"""), server.patchBodies)
            readReceiptsRow().assertIsOff()
        }
    }

    @Test
    fun readReceipts_turningOnFromOffIssuesOnePatch() {
        val server = ReadReceiptsServer(stored = false)
        installKoin(readReceipts = server.repository)
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { server.patchBodies.isNotEmpty() }
            waitForIdle()
            assertEquals(listOf("""{"readReceipts":true}"""), server.patchBodies)
            readReceiptsRow().assertIsOn()
        }
    }

    @Test
    fun readReceipts_aFailedWriteRevertsAndShowsTheError() {
        installKoin(readReceipts = ReadReceiptsServer(stored = true, patchStatus = HttpStatusCode.InternalServerError).repository)
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(READ_RECEIPTS_ERROR).fetchSemanticsNodes().isNotEmpty() }
            readReceiptsRow().assertIsOn()
        }
    }

    @Test
    fun readReceipts_aFailedSeedLeavesTheRowDisabledWithoutASwitch() {
        val server = ReadReceiptsServer(getStatus = HttpStatusCode.InternalServerError)
        installKoin(readReceipts = server.repository)
        runComposeUiTest {
            openSettings()
            waitUntil(timeoutMillis = 5_000) { server.gets == 1 }
            waitForIdle()
            // No switch, so no assumed on or off for a setting that is on by default (design D8).
            onAllNodes(isToggleable() and hasText(READ_RECEIPTS, substring = true)).assertCountEquals(0)
            onNodeWithText(READ_RECEIPTS).performScrollTo().assertIsNotEnabled().performClick()
            waitForIdle()
            assertEquals(emptyList(), server.patchBodies)
        }
    }

    @Test
    fun readReceipts_aFreeCallerCanChangeIt() {
        val server = ReadReceiptsServer(stored = true)
        installKoin(
            hideDistance = FakeHideDistanceRepository(initial = HideDistanceState(hideDistance = false, premium = false)),
            privateProfile = FakePrivateProfileRepository(initial = PrivateProfileState(privateProfile = false, premium = false)),
            readReceipts = server.repository,
        )
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { server.patchBodies.isNotEmpty() }
            waitForIdle()
            assertEquals(1, server.patchBodies.size)
            for (text in listOf(HIDE_DISTANCE_UPSELL, PRIVATE_PROFILE_UPSELL, ACTIVATING, PAYWALL_CTA)) {
                onNodeWithText(text).assertDoesNotExist()
            }
        }
    }

    @Test
    fun readReceipts_aSecondTapDuringTheWriteIsIgnored() {
        val gate = CompletableDeferred<Unit>()
        val server = ReadReceiptsServer(stored = true, patchGate = gate)
        installKoin(readReceipts = server.repository)
        runComposeUiTest {
            openSettings()
            awaitSeeded()
            readReceiptsRow().performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { server.patchBodies.isNotEmpty() }
            readReceiptsRow().performClick()
            readReceiptsRow().performClick()
            waitForIdle()
            assertEquals(1, server.patchBodies.size, "taps during the in-flight PATCH send nothing")
            gate.complete(Unit)
            waitForIdle()
            assertEquals(1, server.patchBodies.size)
        }
    }
}
