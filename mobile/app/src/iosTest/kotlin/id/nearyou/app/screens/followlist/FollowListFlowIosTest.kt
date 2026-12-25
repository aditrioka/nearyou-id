package id.nearyou.app.screens.followlist

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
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
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.theme.NearYouTheme
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iOS counterpart to the Robolectric [FollowListScreenTest] — the follow-list surface
 * (`mobile-follow-lists`) run natively on the iOS simulator. Covers both tabs present, a row tap firing
 * the profile navigation, and the empty state, reusing the commonTest [FakeFollowListFlow]. K/N-legal fn
 * names (no `,()#`); see `ProfileFlowIosTest` for the v1-API + iosTest-placement rationale.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class FollowListFlowIosTest {
    private fun installKoin(
        fake: FakeFollowListFlow,
        // Every profile read answers with the lists' owner, whose name is in no row.
        profile: FakeProfileFlow =
            FakeProfileFlow(ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile("p1").copy(displayName = "Sari Uji"))),
    ) {
        startFlowTestKoin(
            module {
                single<FollowListFlow> { fake }
                single<ProfileFlow> { profile }
            },
        )
    }

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun bothTabsRenderOverThePager() =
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
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Sari Uji").fetchSemanticsNodes().isNotEmpty() }
        }

    @Test
    fun rowTapNavigatesToProfile() =
        runComposeUiTest {
            var opened: String? = null
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        FollowListOutcome.Loaded(
                            FollowListPage(
                                listOf(
                                    FollowListUser(
                                        "u-9",
                                        "raka.jkt",
                                        "Raka Pratama",
                                        isPremium = false,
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
            assertEquals("u-9", opened)
        }

    @Test
    fun emptyFollowersTabRendersTheEmptyCopy() =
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
    fun inlineToggleFlipsIkutiToMengikutiWithoutNavigating() =
        runComposeUiTest {
            var opened: String? = null
            val profile = FakeProfileFlow(followOutcome = FollowToggleOutcome.Followed)
            installKoin(
                FakeFollowListFlow().apply {
                    responder = { _, _ ->
                        FollowListOutcome.Loaded(
                            FollowListPage(
                                listOf(
                                    FollowListUser(
                                        "u-9",
                                        "raka.jkt",
                                        "Raka Pratama",
                                        isPremium = false,
                                        followedByViewer = false,
                                        isSelf = false,
                                    ),
                                ),
                                null,
                            ),
                        )
                    }
                },
                profile,
            )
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
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Ikuti").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag(FOLLOW_LIST_TOGGLE_TAG).performClick()
            // The followed row adds a second "Mengikuti" node next to the tab label.
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Mengikuti").fetchSemanticsNodes().size == 2 }
            assertEquals("u-9", profile.followedUserId)
            assertEquals(null, opened)
        }
}
