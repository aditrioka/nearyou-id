package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.distance.DistanceRenderer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The compact relative age of the default [PostCardTest] post (18 min 30 s old). */
private const val AGE = "18 mnt"

private const val PREMIUM_BADGE = "Akun Premium"

/**
 * Render coverage of the shared `ui/components` post card (`mobile-post-card` capability) — the
 * ONE card implementation Nearby + Global consume (audit 05-#11 post-card half). Covers: the
 * identity header (display name + @handle + time-as-TEXT), the structural no-PII guarantee, the
 * liked-state icon variants + the accessible toggled state, the interactive ACTION ROW contract
 * (`mobile-inline-post-actions` + `mobile-profile`: four click targets — the card + the identity
 * header (→ author profile) + the like + the reply affordances; the affordances + identity route to
 * their own callbacks WITHOUT firing the whole-card open; counts only above zero), the optional send
 * affordance (`mobile-post-card-send-message`: a fifth target at the right edge, only when supplied),
 * the Nearby-vs-Global distance split via the shared
 * `DistanceRenderer`, the empty-meta-row omission, the maximal-length (V2 50/60) single-line
 * ellipsis treatment, and light+dark token rendering.
 *
 * `@Suppress("DEPRECATION")`: the suite keeps the v1 `runComposeUiTest` API the sibling screen
 * tests use — migrating to v2 is the tracked follow-up per docs/11 § 2.7, not drive-by churn.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class PostCardTest {
    private fun model(
        authorUsername: String = "raka.jkt",
        authorDisplayName: String = "Raka Pratama",
        content: String = "Ada yang tau kenapa Jalan Senopati ditutup?",
        cityName: String = "Jakarta Selatan",
        distanceM: Double? = 5400.0,
        // 18 min 30 s old: mid-minute, so the label reads "18 mnt" for the whole test (design Risks).
        createdAt: String = (Clock.System.now() - 18.minutes - 30.seconds).toString(),
        likedByViewer: Boolean = false,
        replyCount: Int = 4,
        likeCount: Int? = null,
        imageUrl: String? = null,
        editedAt: String? = null,
        authorIsPremium: Boolean = false,
    ) = PostCardModel(
        id = "p1",
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        content = content,
        cityName = cityName,
        distanceM = distanceM,
        createdAt = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        likeCount = likeCount,
        imageUrl = imageUrl,
        editedAt = editedAt,
        authorIsPremium = authorIsPremium,
    )

    /** Composes the card under [NearYouTheme] with recording-or-no-op callbacks. */
    @Composable
    private fun Card(
        model: PostCardModel,
        onOpen: () -> Unit = {},
        onToggleLike: () -> Unit = {},
        onReplyShortcut: () -> Unit = {},
        onOpenProfile: () -> Unit = {},
        darkTheme: Boolean = false,
        onReport: (() -> Unit)? = null,
        onBlock: (() -> Unit)? = null,
        onDelete: (() -> Unit)? = null,
        onSendMessage: (() -> Unit)? = null,
    ) {
        NearYouTheme(darkTheme = darkTheme) {
            PostCard(
                model = model,
                onOpen = onOpen,
                onToggleLike = onToggleLike,
                onReplyShortcut = onReplyShortcut,
                onOpenProfile = onOpenProfile,
                onReport = onReport,
                onBlock = onBlock,
                onDelete = onDelete,
                onSendMessage = onSendMessage,
            )
        }
    }

    @Test
    fun identityHeaderRendersDisplayNameHandleAndTimeAsText() =
        runComposeUiTest {
            setContent { Card(model = model()) }
            onNodeWithText("Raka Pratama").assertIsDisplayed()
            onNodeWithText("@raka.jkt").assertIsDisplayed()
            // The time label is plain text in the header (the clock glyph is gone — the
            // mobile-design-system delta).
            onNodeWithText(AGE).assertIsDisplayed()
        }

    // mobile-post-card § "The time label is the compact relative age" (frame 1's "@raka.jkt · 5 mnt").
    @Test
    fun timeLabelIsTheCompactRelativeAgeNotTheIsoDate() =
        runComposeUiTest {
            val createdAt = (Clock.System.now() - 18.minutes - 30.seconds).toString()
            setContent { Card(model = model(createdAt = createdAt)) }
            onNodeWithText(AGE).assertIsDisplayed()
            onAllNodesWithText(createdAt.substringBefore('T'), substring = true).assertCountEquals(0)
        }

    @Test
    fun noAuthorUuidOrRawCoordinateAppearsInTheTree() =
        runComposeUiTest {
            // PostCardModel structurally carries no UUID/coordinates; this pins the rendered tree.
            setContent { Card(model = model()) }
            onAllNodesWithText("11111111", substring = true).assertCountEquals(0)
            onAllNodesWithText("-6.21", substring = true).assertCountEquals(0)
            onAllNodesWithText("106.85", substring = true).assertCountEquals(0)
        }

    @Test
    fun likedStateSwitchesTheLikeIconVariant() =
        runComposeUiTest {
            setContent { Card(model = model(likedByViewer = true)) }
            onNodeWithTag(POST_CARD_LIKE_FILLED_TAG, useUnmergedTree = true).assertExists()
        }

    @Test
    fun unlikedStateRendersTheOutlinedVariant() =
        runComposeUiTest {
            setContent { Card(model = model(likedByViewer = false)) }
            onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).assertExists()
        }

    @Test
    fun fourClickTargets_andIdentityTapFiresOnOpenProfileNotTheWholeCardOpen() =
        runComposeUiTest {
            var opened = 0
            var profile = 0
            setContent { Card(model = model(), onOpen = { opened++ }, onOpenProfile = { profile++ }) }
            // FOUR click targets in the whole tree — the card itself, the identity header (→ author
            // profile, mobile-profile), plus the action row's like + reply affordances. No send affordance
            // without an onSendMessage (own post / no ChatFlow — mobile-post-card-send-message: no dead control).
            onAllNodes(hasClickAction()).assertCountEquals(4)
            onNodeWithTag(POST_CARD_SEND_ACTION_TAG).assertDoesNotExist()
            // The name line and the avatar each fire onOpenProfile, NOT the whole-card open.
            onNodeWithTag(POST_CARD_IDENTITY_TAG, useUnmergedTree = true).performClick()
            assertEquals(1, profile, "the identity tap fires onOpenProfile exactly once")
            onNodeWithTag(POST_CARD_AVATAR_TAG, useUnmergedTree = true).performTouchInput { click() }
            assertEquals(2, profile, "so does the avatar")
            assertEquals(0, opened, "neither fires the whole-card onOpen")
        }

    // ---- mobile-post-card-send-message: the card "kirim pesan" affordance ----

    @Test
    fun fiveClickTargetsWithSend_andSendFiresOnlyOnSendMessage() =
        runComposeUiTest {
            var sent = 0
            var opened = 0
            var profile = 0
            var liked = 0
            var replied = 0
            setContent {
                Card(
                    model = model(),
                    onOpen = { opened++ },
                    onOpenProfile = { profile++ },
                    onToggleLike = { liked++ },
                    onReplyShortcut = { replied++ },
                    onSendMessage = { sent++ },
                )
            }
            onAllNodes(hasClickAction()).assertCountEquals(5)
            onNodeWithTag(POST_CARD_SEND_ACTION_TAG).performClick()
            assertEquals(1, sent, "the send affordance fires onSendMessage exactly once")
            assertEquals(listOf(0, 0, 0, 0), listOf(opened, profile, liked, replied), "no other callback fires")
            // The card body still opens the detail — and does not fire the send.
            onNodeWithText("Ada yang tau kenapa Jalan Senopati ditutup?").performClick()
            assertEquals(1, opened)
            assertEquals(1, sent, "a card-body tap does not fire onSendMessage")
        }

    @Test
    fun sendSitsAfterReplyAndLike_isLabelledKirimPesan_andMeetsTheTouchTarget() =
        runComposeUiTest {
            setContent { Card(model = model(), onSendMessage = {}) }
            val x = { tag: String -> onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x }
            val reply = x(POST_CARD_REPLY_ACTION_TAG)
            val send = x(POST_CARD_SEND_ACTION_TAG)
            val like = x(POST_CARD_LIKE_ACTION_TAG)
            assertTrue(reply < like && like < send, "frame 1 order is balas · suka · kirim pesan ($reply, $like, $send)")
            onNodeWithTag(POST_CARD_SEND_ACTION_TAG)
                .assertContentDescriptionEquals("Kirim pesan")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }

    @Test
    fun noKebabRendersWhenTheReportActionIsAbsent() =
        runComposeUiTest {
            // timeline-card-report-kebab + timeline-card-block-kebab: onReport = onBlock = null (the
            // defaults) → no kebab icon node, no overflow menu — byte-identical affordance surface to
            // the pre-kebab card.
            setContent { Card(model = model()) }
            onNodeWithTag(POST_CARD_KEBAB_TAG).assertDoesNotExist()
        }

    @Test
    fun kebabBlokirFiresOnBlock_withoutFiringOpenOrOpenProfile() =
        runComposeUiTest {
            var blocked = 0
            var opened = 0
            var profile = 0
            setContent {
                Card(
                    model = model(),
                    onOpen = { opened++ },
                    onOpenProfile = { profile++ },
                    onBlock = { blocked++ },
                )
            }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            // The item copy is the docs/03 kebab contract: "Blokir @{username}".
            onNodeWithText("Blokir @raka.jkt").assertIsDisplayed()
            onNodeWithTag(POST_CARD_BLOCK_ITEM_TAG).performClick()
            assertEquals(1, blocked, "the Blokir item fires onBlock exactly once")
            assertEquals(0, opened, "the kebab flow does NOT fire the whole-card onOpen")
            assertEquals(0, profile, "the kebab flow does NOT fire the identity onOpenProfile")
        }

    @Test
    fun eitherActionAloneShowsTheKebab_withOnlyItsOwnItem() =
        runComposeUiTest {
            // timeline-card-block-kebab: each menu item is gated on its own action.
            setContent { Card(model = model(), onBlock = {}) }
            onNodeWithTag(POST_CARD_KEBAB_TAG).assertIsDisplayed()
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            onNodeWithTag(POST_CARD_BLOCK_ITEM_TAG).assertIsDisplayed()
            onNodeWithTag(POST_CARD_REPORT_ITEM_TAG).assertDoesNotExist()
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).assertDoesNotExist()
        }

    @Test
    fun reportActionAloneOffersNoBlockItem() =
        runComposeUiTest {
            setContent { Card(model = model(), onReport = {}) }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            onNodeWithTag(POST_CARD_REPORT_ITEM_TAG).assertIsDisplayed()
            onNodeWithTag(POST_CARD_BLOCK_ITEM_TAG).assertDoesNotExist()
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).assertDoesNotExist()
        }

    // ---- mobile-post-deletion: the own-post "Hapus postingan" item ----

    @Test
    fun kebabHapusFiresOnDelete_withoutFiringOpenOrOpenProfile() =
        runComposeUiTest {
            var deleted = 0
            var opened = 0
            var profile = 0
            setContent {
                Card(model = model(), onOpen = { opened++ }, onOpenProfile = { profile++ }, onDelete = { deleted++ })
            }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            onNodeWithText("Hapus postingan").assertIsDisplayed()
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).performClick()
            assertEquals(1, deleted, "the Hapus item fires onDelete exactly once")
            assertEquals(0, opened, "the kebab flow does NOT fire the whole-card onOpen")
            assertEquals(0, profile, "the kebab flow does NOT fire the identity onOpenProfile")
        }

    @Test
    fun anOwnPostMenu_offersOnlyHapus() =
        runComposeUiTest {
            setContent { Card(model = model(), onDelete = {}) }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            onNodeWithTag(POST_CARD_DELETE_ITEM_TAG).assertIsDisplayed()
            onNodeWithTag(POST_CARD_REPORT_ITEM_TAG).assertDoesNotExist()
            onNodeWithTag(POST_CARD_BLOCK_ITEM_TAG).assertDoesNotExist()
        }

    // mobile-post-card: with all three actions the own-content destructive item leads — Hapus, Laporkan, Blokir.
    // positionInRoot (not boundsInRoot): the three items share the menu popup's root.
    @Test
    fun kebabOrder_withAllThreeActions_isHapusThenLaporkanThenBlokir() =
        runComposeUiTest {
            setContent { Card(model = model(), onReport = {}, onBlock = {}, onDelete = {}) }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            val y =
                listOf(POST_CARD_DELETE_ITEM_TAG, POST_CARD_REPORT_ITEM_TAG, POST_CARD_BLOCK_ITEM_TAG)
                    .map { onNodeWithTag(it).fetchSemanticsNode().positionInRoot.y }
            assertEquals(3, y.distinct().size, "three distinct rows (y = $y)")
            assertEquals(y.sorted(), y, "menu order is Hapus, Laporkan, Blokir (y = $y)")
        }

    @Test
    fun suppliedReportAction_addsExactlyTheKebabAsAFifthClickTarget() =
        runComposeUiTest {
            // timeline-card-report-kebab: with a report action the interactive targets are exactly
            // FIVE (menu closed) — card, identity header, like, reply, kebab.
            setContent { Card(model = model(), onReport = {}) }
            onAllNodes(hasClickAction()).assertCountEquals(5)
            onNodeWithTag(POST_CARD_KEBAB_TAG).assertIsDisplayed()
        }

    @Test
    fun kebabLaporkanFiresOnReport_withoutFiringOpenOrOpenProfile() =
        runComposeUiTest {
            var reported = 0
            var opened = 0
            var profile = 0
            setContent {
                Card(
                    model = model(),
                    onOpen = { opened++ },
                    onOpenProfile = { profile++ },
                    onReport = { reported++ },
                )
            }
            onNodeWithTag(POST_CARD_KEBAB_TAG).performClick()
            onNodeWithTag(POST_CARD_REPORT_ITEM_TAG).performClick()
            assertEquals(1, reported, "the Laporkan item fires onReport exactly once")
            assertEquals(0, opened, "the kebab flow does NOT fire the whole-card onOpen")
            assertEquals(0, profile, "the kebab flow does NOT fire the identity onOpenProfile")
        }

    @Test
    fun actionAffordancesRouteToTheirCallbacks_withoutFiringTheWholeCardOpen() =
        runComposeUiTest {
            var opened = 0
            var liked = 0
            var replied = 0
            setContent {
                Card(
                    model = model(),
                    onOpen = { opened++ },
                    onToggleLike = { liked++ },
                    onReplyShortcut = { replied++ },
                )
            }
            onNodeWithTag(POST_CARD_LIKE_ACTION_TAG).performClick()
            assertEquals(1, liked, "the like affordance fires onToggleLike exactly once")
            assertEquals(0, opened, "the like tap does NOT fire the whole-card onOpen")
            onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).performClick()
            assertEquals(1, replied, "the reply affordance fires onReplyShortcut exactly once")
            assertEquals(0, opened, "the reply tap does NOT fire the whole-card onOpen")
            assertEquals(1, liked, "the reply tap does not re-fire the like callback")
        }

    @Test
    fun countsShowOnlyWhenThereIsSomethingToCount() =
        runComposeUiTest {
            setContent {
                Column {
                    Card(model = model(replyCount = 4, likeCount = 1200))
                    Card(model = model(content = "kedua", replyCount = 0, likeCount = 0))
                    Card(model = model(content = "ketiga", replyCount = 0, likeCount = null))
                }
            }
            onAllNodes(hasTestTag(POST_CARD_COUNT_TAG), useUnmergedTree = true).assertCountEquals(2)
            // A shown number is part of what a screen reader says, once: the action has no text besides its description.
            onAllNodes(hasTestTag(POST_CARD_REPLY_ACTION_TAG))[0]
                .assertContentDescriptionEquals("Balas, 4 balasan")
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            onAllNodes(hasTestTag(POST_CARD_LIKE_ACTION_TAG))[0].assertContentDescriptionEquals("Suka, 1200 suka")
            onAllNodes(hasTestTag(POST_CARD_LIKE_ACTION_TAG))[2].assertContentDescriptionEquals("Suka")
        }

    @Test
    @Config(qualifiers = "w411dp-h914dp")
    fun actionGlyphsKeepEqualDistances_atEveryWidth_withAndWithoutCounts() =
        runComposeUiTest {
            var width by mutableStateOf(360.dp)
            var post by mutableStateOf(model(replyCount = 0))
            setContent { Box(Modifier.width(width)) { Card(model = post, onSendMessage = {}) } }
            for (w in listOf(360.dp, 411.dp)) {
                width = w
                val seen =
                    listOf(0 to null, 12 to 345).map { (replies, likes) ->
                        post = model(replyCount = replies, likeCount = likes)
                        waitForIdle()
                        val reply = onNodeWithTag(POST_CARD_REPLY_ACTION_TAG).getUnclippedBoundsInRoot().left + 14.dp
                        val like = onNodeWithTag(POST_CARD_LIKE_OUTLINED_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot().left
                        val send = onNodeWithTag(POST_CARD_SEND_ACTION_TAG).getUnclippedBoundsInRoot().left + 14.dp
                        val text = onNodeWithText(post.content, useUnmergedTree = true).getUnclippedBoundsInRoot().left
                        assertEquals(text.value, reply.value, 0.6f, "reply starts at the text's edge")
                        assertEquals((like - reply).value, (send - like).value, 1f, "equal distances at $w")
                        listOf(reply, like, send)
                    }
                assertEquals(seen[0], seen[1], "counts move no glyph")
            }
        }

    @Test
    fun everyTargetIsAtLeast48dp_andTheActionsDoNotOverlap() =
        runComposeUiTest {
            setContent { Card(model = model(replyCount = 0), onSendMessage = {}, onReport = {}) }
            val actions =
                listOf(POST_CARD_REPLY_ACTION_TAG, POST_CARD_LIKE_ACTION_TAG, POST_CARD_SEND_ACTION_TAG).map { tag ->
                    onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
                }
            assertTrue(actions[0].right <= actions[1].left && actions[1].right <= actions[2].left, "no overlap: $actions")
            // The kebab is drawn at 40 dp; its target reaches 4 dp further on every side.
            onNodeWithTag(POST_CARD_KEBAB_TAG).performTouchInput { click(Offset(-3f, height + 3f)) }
            onNodeWithTag(POST_CARD_REPORT_ITEM_TAG).assertIsDisplayed()
        }

    // mobile-post-card § "Posts are flat rows without gaps".
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun postsAreFlatRowsWithoutGaps() =
        runComposeUiTest {
            setContent {
                Column(Modifier.width(411.dp)) {
                    Box(Modifier.testTag("satu")) { Card(model = model(content = "satu")) }
                    Box(Modifier.testTag("dua")) { Card(model = model(content = "dua")) }
                }
            }
            val first = onNodeWithTag("satu").getUnclippedBoundsInRoot()
            assertEquals(411f, (first.right - first.left).value, 0.5f)
            assertEquals(first.bottom, onNodeWithTag("dua").getUnclippedBoundsInRoot().top)
            assertTrue(first.bottom - first.top < 120.dp, "one line of text, a city, no image: ${first.bottom - first.top}")
            val avatar = onAllNodes(hasTestTag(POST_CARD_AVATAR_TAG), useUnmergedTree = true)[0].getUnclippedBoundsInRoot()
            assertEquals(12f, avatar.left.value, 0.5f)
        }

    @Test
    fun affordancesCarryContentDescriptions_andTheLikeStateIsAnnounced() =
        runComposeUiTest {
            setContent {
                Column {
                    Card(model = model(likedByViewer = true))
                    Card(model = model(content = "kedua", likedByViewer = false))
                }
            }
            // Both affordances are labeled via stringResource (post_card_action_*), and the like
            // affordance announces its toggled state via stateDescription (post_card_like_state_*)
            // — the liked state is never visual-only. The reply description folds in the count
            // (model() default replyCount = 4) so TalkBack announces it, not just "Balas".
            onAllNodes(hasTestTag(POST_CARD_REPLY_ACTION_TAG))[0].assertContentDescriptionEquals("Balas, 4 balasan")
            val likeNodes = onAllNodes(hasTestTag(POST_CARD_LIKE_ACTION_TAG))
            likeNodes[0].assertContentDescriptionEquals("Suka")
            likeNodes[0].assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Disukai"))
            likeNodes[1].assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Belum disukai"))
        }

    @Test
    fun nearbyVariantRendersSharedRendererDistance_globalVariantRendersNone() =
        runComposeUiTest {
            setContent {
                Column {
                    Card(model = model(distanceM = 1234.5))
                    Card(model = model(content = "kedua", distanceM = null))
                }
            }
            // DistanceRenderer.render(1234.5) == "5km" (the ≥5km floor) — asserted at the
            // rendered-card level so the card provably consumes the shared renderer.
            onAllNodesWithText("5km").assertCountEquals(1)
            // The null-distance card renders the pin + city but NO distance string — exactly one
            // "5km" node exists in the two-card tree, and both cities render.
            onAllNodesWithText("Jakarta Selatan").assertCountEquals(2)
        }

    @Test
    fun emptyCityAndNullDistanceHideTheLocationMetaRow() =
        runComposeUiTest {
            setContent { Card(model = model(cityName = "", distanceM = null)) }
            onNodeWithTag(POST_CARD_PIN_TAG, useUnmergedTree = true).assertDoesNotExist()
            onAllNodesWithText("\"\"").assertCountEquals(0)
        }

    /** The name line at [fontScale] in a row 411 dp wide: name, handle (null when not drawn) and age. */
    private fun identityParts(
        name: String,
        handle: String,
        fontScale: Float,
        check: ComposeUiTest.(name: SemanticsNodeInteraction, handle: SemanticsNodeInteraction, age: DpRect, row: DpRect) -> Unit,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Box(Modifier.width(411.dp).testTag("row")) {
                    Card(model = model(authorDisplayName = name, authorUsername = handle), onReport = {})
                }
            }
        }
        val age = onNodeWithText(AGE, useUnmergedTree = true).assertIsDisplayed()
        val ageLayout = age.fetchSemanticsNode().textLayout()
        assertTrue(ageLayout.getLineRight(0) <= ageLayout.size.width + 1f, "the age shows in full")
        check(
            onNodeWithText(name, useUnmergedTree = true),
            onNodeWithText("@$handle", useUnmergedTree = true),
            age.getUnclippedBoundsInRoot(),
            onNodeWithTag("row").getUnclippedBoundsInRoot(),
        )
    }

    // V2 maxima: display_name VARCHAR(50), username VARCHAR(60). NATIVE graphics: real text widths.
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun maximalLengthIdentityStaysOnOneLine_withoutTheHandle_andWithTheAge() =
        identityParts("N".repeat(50), "u".repeat(60), fontScale = 1f) { name, handle, age, row ->
            val layout = name.assertIsDisplayed().fetchSemanticsNode().textLayout()
            assertEquals(1, layout.lineCount)
            assertTrue(layout.isLineEllipsized(0), "the name ends in an ellipsis")
            // Not drawn, but still read out: TalkBack and VoiceOver get the whole name.
            handle.assertIsNotDisplayed()
            onNodeWithText("@" + "u".repeat(60)).assertExists()
            assertTrue(age.right <= row.right - 30.dp, "the age ends before the menu glyph: $age in $row")
        }

    @Test
    @Config(qualifiers = "w411dp-h914dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theHandleGivesWayBeforeTheName() {
        for (scale in listOf(1f, 2f)) {
            identityParts("Sari Wulandari", "u".repeat(60), fontScale = scale) { name, handle, age, _ ->
                assertFalse(name.fetchSemanticsNode().textLayout().isLineEllipsized(0), "the name is whole at $scale")
                if (scale == 1f) {
                    assertTrue(handle.assertIsDisplayed().fetchSemanticsNode().textLayout().isLineEllipsized(0), "the handle is shortened")
                    val name = name.getUnclippedBoundsInRoot()
                    val handle = handle.getUnclippedBoundsInRoot()
                    assertTrue(name.right < handle.left && handle.right < age.left, "one line, in this order")
                    assertEquals(name.top.value, handle.top.value, 1f)
                } else {
                    handle.assertIsNotDisplayed()
                }
            }
        }
    }

    // The free part of the name line belongs to the row: only the name, the handle and the age open the profile.
    @Test
    fun theSpaceBesideTheAgeOpensThePost() =
        runComposeUiTest {
            var opened = 0
            var profile = 0
            setContent { Card(model = model(), onOpen = { opened++ }, onOpenProfile = { profile++ }) }
            val y = onNodeWithTag(POST_CARD_IDENTITY_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.y
            onNodeWithText("Ada yang tau kenapa Jalan Senopati ditutup?").performTouchInput { click(Offset(right - 60f, y)) }
            assertEquals(1 to 0, opened to profile)
        }

    // content-author-premium-badge: the shared badge sits right after the name, only for a Premium author.
    @Test
    fun premiumAuthorHasTheBadgeAfterTheName() =
        runComposeUiTest {
            setContent { Card(model = model(authorIsPremium = true)) }
            val name = onNodeWithText("Raka Pratama", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val badge = onNodeWithContentDescription(PREMIUM_BADGE, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals(4f, (badge.left - name.right).value, absoluteTolerance = 1f)
            assertTrue(badge.top < name.bottom && badge.bottom > name.top, "the badge is on the name line")
        }

    @Test
    fun otherAuthorsHaveNoBadge() =
        runComposeUiTest {
            setContent { Card(model = model()) }
            onNodeWithContentDescription(PREMIUM_BADGE, useUnmergedTree = true).assertDoesNotExist()
        }

    // With the badge, an image, a distance and an edit: the most a card can hold. VoiceOver must reach the last text of both.
    @Test
    fun voiceOverReadsEveryTextOfTheHeaderAndOfTheCard() =
        runComposeUiTest {
            val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
            val post = model(content = "ISI", authorIsPremium = true, imageUrl = "https://img.example/abc/p1/public", editedAt = editedAt)
            setContent { Card(model = post) }
            assertEquals(listOf("Raka Pratama", PREMIUM_BADGE, "@raka.jkt", AGE), voiceOverParts("Raka Pratama"))
            assertEquals(
                listOf("ISI", "Gambar pada postingan", "Jakarta Selatan", DistanceRenderer.render(5400.0), "Diedit 5 menit lalu"),
                voiceOverParts("ISI"),
            )
        }

    /** How the text node was laid out. */
    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    // NATIVE graphics: real text widths, so the name does overflow and must give way.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longNameGivesWayToTheBadge() =
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(320.dp)) {
                        Card(
                            model = model(authorDisplayName = "N".repeat(50), authorIsPremium = true),
                            onReport = {},
                        )
                    }
                }
            }
            val badge = onNodeWithContentDescription(PREMIUM_BADGE, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val kebab = onNodeWithTag(POST_CARD_KEBAB_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals(16f, (badge.right - badge.left).value, absoluteTolerance = 0.5f)
            assertTrue(badge.right <= kebab.left, "badge $badge must end before the menu $kebab")
            val name = onNodeWithText("N".repeat(50), useUnmergedTree = true).fetchSemanticsNode()
            assertEquals(1, name.textLayout().lineCount, "the name stays on one line")
        }

    @Test
    fun rendersUnderTheDarkScheme() =
        runComposeUiTest {
            setContent { Card(model = model(), darkTheme = true) }
            onNodeWithText("Raka Pratama").assertIsDisplayed()
            onNodeWithText("@raka.jkt").assertIsDisplayed()
        }

    // image-attached-posts — the attached image renders below the content when imageUrl is non-null and is
    // ABSENT (the card byte-identical to the pre-image baseline) when null (spec § "Card renders the
    // attached image when imageUrl is present, and nothing when absent"). The actual bytes never decode in
    // Robolectric (no network/GPU) — this asserts the AsyncImage NODE is composed/omitted by the imageUrl
    // guard, which is the spec's behavioral contract; real decode is an emulator/device verify.

    @Test
    fun attachedImageRendersWhenImageUrlPresent_withResourceAltText() =
        runComposeUiTest {
            setContent { Card(model = model(imageUrl = "https://img.example/abc/p1/public")) }
            // The image node exists below the content and carries the resource-backed alt text
            // (post_image_alt) as a non-empty contentDescription (never a literal/null).
            onNodeWithTag(POST_CARD_IMAGE_TAG, useUnmergedTree = true)
                .assertExists()
                .assertContentDescriptionEquals("Gambar pada postingan")
        }

    @Test
    fun noImageElementWhenImageUrlNull() =
        runComposeUiTest {
            setContent { Card(model = model(imageUrl = null)) }
            // The no-image card renders NO image element — unchanged from the pre-image baseline.
            onNodeWithTag(POST_CARD_IMAGE_TAG, useUnmergedTree = true).assertDoesNotExist()
        }

    // mobile-post-card § "The card shows the \"Diedit\" label for an edited post" (timeline-card-edited-badge).
    @Test
    fun editedPostShowsThePostDetailDieditLabelWithTheSentenceAge() =
        runComposeUiTest {
            // 5 min 30 s ago: mid-minute, so the sentence age reads "5 menit lalu" for the whole test.
            val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
            setContent { Card(model = model(editedAt = editedAt)) }
            val label =
                onNodeWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .assertTextEquals("Diedit 5 menit lalu")
                    .getUnclippedBoundsInRoot()
            val distance = onNodeWithText(DistanceRenderer.render(5400.0), useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(distance.right < label.left, "after the distance, on the same line")
            assertEquals(distance.top.value, label.top.value, 1f)
        }

    // mobile-post-card § "A wrapped location line has no loose separator".
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aWrappedLocationLineHasNoLooseSeparator() =
        runComposeUiTest {
            val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
            var city by mutableStateOf("")
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(320.dp)) { Card(model = model(cityName = city, editedAt = editedAt)) }
                }
            }
            for (name in listOf("Jakarta Selatan", "Bogor")) {
                city = name
                waitForIdle()
                val distance = DistanceRenderer.render(5400.0)
                val parts =
                    listOf(name, distance, "Diedit 5 menit lalu").map { part ->
                        onNodeWithText(part, useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
                    }
                assertTrue(parts.last().top >= parts.first().bottom, "the line does wrap: $parts")
                val dots = onAllNodes(hasTestTag(POST_META_SEPARATOR_TAG), useUnmergedTree = true)
                dots.fetchSemanticsNodes().forEachIndexed { index, node ->
                    if (!node.layoutInfo.isPlaced) return@forEachIndexed
                    val dot = dots[index].getUnclippedBoundsInRoot()
                    val beside = parts.filter { it.top < dot.bottom && it.bottom > dot.top }
                    // The first dots of the tree belong to the name line, which has its own test.
                    if (beside.isEmpty()) return@forEachIndexed
                    assertTrue(
                        beside.any { it.right <= dot.left } && beside.any { it.left >= dot.right },
                        "$dot stands between two of $beside",
                    )
                }
            }
        }

    @Test
    fun uneditedPostShowsNoDieditLabel() =
        runComposeUiTest {
            setContent { Card(model = model(editedAt = null)) }
            onNodeWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true).assertDoesNotExist()
            onAllNodesWithText("Diedit", substring = true).assertCountEquals(0)
        }

    @Test
    fun editedLabelStillRendersWhenTheLocationMetaRowIsOmitted() =
        runComposeUiTest {
            val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
            setContent { Card(model = model(cityName = "", distanceM = null, editedAt = editedAt)) }
            onNodeWithTag(POST_CARD_PIN_TAG, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun tappingTheEditedLabelOpensTheDetail_andAddsNoClickTarget() =
        runComposeUiTest {
            var opened = 0
            var liked = 0
            var replied = 0
            var profile = 0
            val editedAt = (Clock.System.now() - 5.minutes - 30.seconds).toString()
            setContent {
                Card(
                    model = model(editedAt = editedAt),
                    onOpen = { opened++ },
                    onToggleLike = { liked++ },
                    onReplyShortcut = { replied++ },
                    onOpenProfile = { profile++ },
                )
            }
            // Still the four click targets: the label is plain text, not a fifth affordance.
            onAllNodes(hasClickAction()).assertCountEquals(4)
            onNodeWithTag(POST_CARD_EDITED_LABEL_TAG, useUnmergedTree = true).performClick()
            assertEquals(1, opened, "a tap on the label falls through to the whole-card onOpen")
            assertEquals(0, liked + replied + profile, "a tap on the label fires no other callback")
        }
}
