package id.nearyou.app.screens.followlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import id.nearyou.app.followlist.FakeFollowListFlow
import id.nearyou.app.followlist.FollowListFlow
import id.nearyou.app.followlist.FollowListOutcome
import id.nearyou.app.followlist.FollowListPage
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.followlist.FollowListUser
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.FollowToggleOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.app.ui.components.FollowToggle
import id.nearyou.app.ui.components.UserRow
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

private const val OWNER = "Sari Uji"
private const val ROW_UUID = "11111111-1111-1111-1111-111111111111"

/**
 * Robolectric render coverage of the follow-list surface (`mobile-follow-lists`). Covers both tabs
 * present, the two empty states (per tab), a row tap firing the profile navigation, and the
 * no-UUID-in-tree guard. Uses the commonTest [FakeFollowListFlow]; Release-excluded (the `*ScreenTest`
 * host-activity convention).
 *
 * `@Suppress("DEPRECATION")`: keeps the v1 `runComposeUiTest` API the sibling screen tests use.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class FollowListScreenTest {
    private fun installKoin(
        fake: FakeFollowListFlow,
        profile: FakeProfileFlow = ownersProfile(),
    ): FakeFollowListFlow {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin {
            modules(
                module {
                    single<FollowListFlow> { fake }
                    single<ProfileFlow> { profile }
                },
            )
        }
        return fake
    }

    /** Every profile read answers with the lists' owner, whose name is in no row. */
    private fun ownersProfile(followOutcome: FollowToggleOutcome = FollowToggleOutcome.Followed) =
        FakeProfileFlow(
            profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("p1").copy(displayName = OWNER)),
            followOutcome = followOutcome,
        )

    private fun ComposeUiTest.showList(onOpenProfile: (String) -> Unit = {}) {
        setContent {
            KoinContext {
                NearYouTheme {
                    FollowListScreen(
                        userId = "p1",
                        initialTab = FollowListTab.Followers,
                        onBack = {},
                        onOpenProfile = onOpenProfile,
                    )
                }
            }
        }
    }

    private fun rakaRow(): FollowListUser =
        FollowListUser(ROW_UUID, "raka.jkt", "Raka Pratama", isPremium = false, followedByViewer = false, isSelf = false)

    private fun page(vararg users: FollowListUser): FollowListOutcome = FollowListOutcome.Loaded(FollowListPage(users.toList(), null))

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    private fun row(
        userId: String,
        displayName: String,
        username: String,
    ): FollowListOutcome =
        FollowListOutcome.Loaded(
            FollowListPage(
                listOf(FollowListUser(userId, username, displayName, isPremium = false, followedByViewer = false, isSelf = false)),
                null,
            ),
        )

    @Test
    fun bothTabs_arePresent() =
        runComposeUiTest {
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(emptyList(), null)) } })
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(
                            userId = "p1",
                            initialTab = FollowListTab.Followers,
                            onBack = {},
                            onOpenProfile = {},
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Pengikut").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Pengikut").assertExists()
            onNodeWithText("Mengikuti").assertExists()
        }

    @Test
    fun followersTab_emptyState_showsTheNoFollowersCopy() =
        runComposeUiTest {
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(emptyList(), null)) } })
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(
                            userId = "p1",
                            initialTab = FollowListTab.Followers,
                            onBack = {},
                            onOpenProfile = {},
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Belum ada pengikut").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Belum ada pengikut").assertExists()
        }

    @Test
    fun followingTab_emptyState_showsTheNotFollowingCopy() =
        runComposeUiTest {
            // Open directly on the Following tab so its empty copy renders without a swipe.
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> FollowListOutcome.Loaded(FollowListPage(emptyList(), null)) } })
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(
                            userId = "p1",
                            initialTab = FollowListTab.Following,
                            onBack = {},
                            onOpenProfile = {},
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Belum mengikuti siapa pun").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Belum mengikuti siapa pun").assertExists()
        }

    @Test
    fun theBar_hasTheNameOfTheListsOwner() =
        runComposeUiTest {
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> page(rakaRow()) } })
            showList()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(OWNER).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(onNodeWithText(OWNER).getUnclippedBoundsInRoot().bottom <= BarHeight)
            onNodeWithContentDescription("Kembali").assertIsDisplayed()
        }

    @Test
    fun aFailedReadOfTheOwner_leavesTheListAlone() =
        runComposeUiTest {
            installKoin(
                FakeFollowListFlow().apply { responder = { _, _ -> page(rakaRow()) } },
                FakeProfileFlow(profileOutcome = ProfileOutcome.NetworkError),
            )
            showList()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOW_LIST_BACK_TAG).assertIsDisplayed()
            onNode(isHeading()).assertDoesNotExist()
            onNodeWithTag(FOLLOW_LIST_STATE_TAG).assertDoesNotExist()
        }

    // mobile-design-system § "List states share one centered look": also at 200% on a low screen.
    @Test
    @Config(qualifiers = "w360dp-h360dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFailedList_canBeRetriedOnALowScreenWithLargeText() =
        runComposeUiTest {
            val lists = installKoin(FakeFollowListFlow().apply { responder = { _, _ -> FollowListOutcome.NetworkError } })
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    KoinContext {
                        NearYouTheme {
                            FollowListScreen(userId = "p1", initialTab = FollowListTab.Followers, onBack = {}, onOpenProfile = {})
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Coba lagi").fetchSemanticsNodes().isNotEmpty() }
            lists.responder = { _, _ -> page(rakaRow()) }
            onNodeWithText("Coba lagi").performScrollTo().assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
        }

    @Test
    fun rowTap_firesOpenProfileWithTheRowUserId() =
        runComposeUiTest {
            var opened: String? = null
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> row(ROW_UUID, "Raka Pratama", "raka.jkt") } })
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(
                            userId = "p1",
                            initialTab = FollowListTab.Followers,
                            onBack = {},
                            onOpenProfile = { opened = it },
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Raka Pratama").performClick()
            waitUntil(timeoutMillis = 5_000) { opened != null }
            assertEquals(ROW_UUID, opened)
        }

    @Test
    fun rowUserIdUuid_isNotInTheRenderedTree() =
        runComposeUiTest {
            installKoin(FakeFollowListFlow().apply { responder = { _, _ -> row(ROW_UUID, "Raka Pratama", "raka.jkt") } })
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(
                            userId = ROW_UUID,
                            initialTab = FollowListTab.Followers,
                            onBack = {},
                            onOpenProfile = {},
                        )
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("@raka.jkt").assertExists()
            onAllNodesWithText("11111111", substring = true).fetchSemanticsNodes().let {
                assertEquals(0, it.size, "the row userId UUID must not be rendered")
            }
        }

    @Test
    fun premiumRow_showsTheBadgeContentDescription() =
        runComposeUiTest {
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        FollowListOutcome.Loaded(
                            FollowListPage(
                                listOf(
                                    FollowListUser(
                                        "u-p",
                                        "sari.bdg",
                                        "Sari Lestari",
                                        isPremium = true,
                                        followedByViewer = false,
                                        isSelf = false,
                                    ),
                                ),
                                null,
                            ),
                        )
                    }
                },
            )
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(userId = "p1", initialTab = FollowListTab.Followers, onBack = {}, onOpenProfile = {})
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Sari Lestari").fetchSemanticsNodes().isNotEmpty() }
            // The Premium badge is an M3 icon carrying the "Akun Premium" content description (not color-only).
            onNodeWithContentDescription("Akun Premium").assertExists()
        }

    // NATIVE graphics: real text widths, so the name does overflow and must give way.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun premiumRow_longNameGivesWayToTheBadge() =
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    Box(Modifier.width(320.dp).testTag("row")) {
                        UserRow(displayName = "N".repeat(50), username = "sari.bdg", isPremium = true, onClick = {})
                    }
                }
            }
            val badge = onNodeWithContentDescription("Akun Premium", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val row = onNodeWithTag("row").getUnclippedBoundsInRoot()
            assertEquals(16f, (badge.right - badge.left).value, absoluteTolerance = 0.5f)
            assertTrue(badge.right <= row.right, "badge $badge stays inside the row $row")
        }

    @Test
    fun tappingMengikutiTab_switchesToTheFollowingContent() =
        runComposeUiTest {
            // Followers empty; Following has a distinct row — tapping the Mengikuti tab reveals it (the
            // tab → pager sync), confirming the tab tap drives the pager.
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { tab, _ ->
                        if (tab == FollowListTab.Following) {
                            FollowListOutcome.Loaded(
                                FollowListPage(
                                    listOf(
                                        FollowListUser(
                                            "u-f",
                                            "sari.bdg",
                                            "Sari Following",
                                            isPremium = false,
                                            followedByViewer = false,
                                            isSelf = false,
                                        ),
                                    ),
                                    null,
                                ),
                            )
                        } else {
                            FollowListOutcome.Loaded(FollowListPage(emptyList(), null))
                        }
                    }
                },
            )
            setContent {
                KoinContext {
                    NearYouTheme {
                        FollowListScreen(userId = "p1", initialTab = FollowListTab.Followers, onBack = {}, onOpenProfile = {})
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Belum ada pengikut").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Mengikuti").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Sari Following").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Sari Following").assertExists()
        }

    // ---- inline follow toggle (mobile-follow-list-inline-follow) ----

    @Test
    fun toggleLabels_followTheViewerFollowState_perRow() =
        runComposeUiTest {
            val profile = ownersProfile()
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        page(
                            FollowListUser("u-a", "raka.jkt", "Raka Pratama", isPremium = false, followedByViewer = false, isSelf = false),
                            FollowListUser("u-b", "sari.bdg", "Sari Lestari", isPremium = false, followedByViewer = true, isSelf = false),
                        )
                    }
                },
                profile,
            )
            showList()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            val toggles = onAllNodesWithTag(FOLLOW_LIST_TOGGLE_TAG)
            toggles.assertCountEquals(2)
            toggles[0].assertTextEquals("Ikuti") // Raka — not followed
            toggles[1].assertTextEquals("Mengikuti") // Sari — followed
            // ON_RESUME fired on first composition, but no row was opened → only the owner's name was read.
            assertEquals(listOf("p1"), profile.loadedUserIds)
        }

    @Test
    fun toggleTap_flipsTheLabel_disablesWhileInFlight_andDoesNotNavigate() =
        runComposeUiTest {
            var opened: String? = null
            val profile = ownersProfile().apply { actionGate = CompletableDeferred() }
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { _, _ -> page(rakaRow()) }
                },
                profile,
            )
            showList(onOpenProfile = { opened = it })
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Ikuti").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).performClick()
            // Optimistic flip, disabled until the write resolves.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Mengikuti").fetchSemanticsNodes().size == 2 }
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).assertTextEquals("Mengikuti").assertIsNotEnabled()
            profile.actionGate!!.complete(Unit)
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(hasTestTag(FOLLOW_LIST_TOGGLE_TAG) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).assertTextEquals("Mengikuti")
            assertEquals(ROW_UUID, profile.followedUserId)
            assertEquals(null, opened, "the toggle consumes its own click — no profile navigation")
        }

    @Test
    fun rowTap_thenResume_reReadsThatRowAndPatchesIt() {
        val profile =
            FakeProfileFlow(
                ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(ROW_UUID, followedByViewer = true).copy(displayName = OWNER)),
            )
        installKoin(FakeFollowListFlow().apply { responder = { _, _ -> page(rakaRow()) } }, profile)
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this)

                override val lifecycle: Lifecycle get() = registry
            }
        var opened: String? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    KoinContext {
                        NearYouTheme {
                            FollowListScreen(
                                userId = "p1",
                                initialTab = FollowListTab.Followers,
                                onBack = {},
                                onOpenProfile = { opened = it },
                            )
                        }
                    }
                }
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Raka Pratama").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("p1"), profile.loadedUserIds)

            // The row opens Raka's profile (the user follows there), then the user comes back.
            onNodeWithText("Raka Pratama").performClick()
            assertEquals(ROW_UUID, opened)
            owner.registry.currentState = Lifecycle.State.CREATED
            owner.registry.currentState = Lifecycle.State.RESUMED
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Mengikuti").fetchSemanticsNodes().size == 2 }
            assertEquals(listOf("p1", ROW_UUID), profile.loadedUserIds)
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).assertTextEquals("Mengikuti")
        }
    }

    @Test
    fun selfRow_rendersNoToggle() =
        runComposeUiTest {
            installKoin(
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            _,
                        ->
                        page(FollowListUser("me", "aku.saja", "Aku Sendiri", isPremium = false, followedByViewer = false, isSelf = true))
                    }
                },
            )
            showList()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Aku Sendiri").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodesWithTag(FOLLOW_LIST_TOGGLE_TAG).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Ikuti").fetchSemanticsNodes().size)
        }

    @Test
    fun rateLimitedToggle_showsTheFollowChurnSnackbar() =
        runComposeUiTest {
            installKoin(
                FakeFollowListFlow().apply {
                    responder = {
                            _,
                            _,
                        ->
                        page(FollowListUser("u-a", "raka.jkt", "Raka Pratama", isPremium = false, followedByViewer = false, isSelf = false))
                    }
                },
                ownersProfile(followOutcome = FollowToggleOutcome.RateLimited(retryAfterSeconds = 60)),
            )
            showList()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Ikuti").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Terlalu banyak aksi ikuti. Coba lagi nanti.").fetchSemanticsNodes().isNotEmpty()
            }
            // Reverted: the row is back to "Ikuti".
            onNodeWithText("Ikuti").assertExists()
        }

    // mobile-follow-lists § "The follow toggle shows its whole label at every text size": the fixed 34 dp cut it.
    private fun toggleAndLabelHeights(
        fontScale: Float,
        check: (toggle: Dp, label: Dp) -> Unit,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NearYouTheme { FollowToggle(followed = true, enabled = true, onClick = {}, modifier = Modifier.testTag("toggle")) }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val label = onNodeWithText("Mengikuti", useUnmergedTree = true).fetchSemanticsNode()
        label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        check(onNodeWithTag("toggle").getUnclippedBoundsInRoot().height, with(density) { layouts.single().multiParagraph.height.toDp() })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun followToggle_atTheLargestTextSizes_isAsTallAsItsLabel() =
        listOf(2f, 3.1f).forEach { scale ->
            toggleAndLabelHeights(scale) { toggle, label -> assertTrue(toggle >= label, "at $scale: $toggle < $label") }
        }

    @Test
    fun followToggle_is36HighUpToTheNormalTextSize() =
        listOf(0.85f, 1f).forEach { scale -> toggleAndLabelHeights(scale) { toggle, _ -> assertEquals(36.dp, toggle) } }
}
