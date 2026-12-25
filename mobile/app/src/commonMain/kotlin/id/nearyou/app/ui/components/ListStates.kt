package id.nearyou.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.billing.rememberPremiumActivating
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_activate_premium
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.ic_cloud_off
import id.nearyou.resources.generated.resources.ic_workspace_premium_filled
import id.nearyou.resources.generated.resources.premium_activating_body
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.timeline_limit_hard
import id.nearyou.resources.generated.resources.timeline_limit_soft
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import id.nearyou.resources.theme.stateTitle
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the soft read-limit banner's "Aktifkan Premium" button. */
const val SOFT_LIMIT_PREMIUM_TAG: String = "softLimitPremium"

/** Test tag on the hard read-limit state's "Aktifkan Premium" button. */
const val HARD_LIMIT_PREMIUM_TAG: String = "hardLimitPremium"

/** Test tag on the hard read-limit state's "Coba lagi" button (shown while Premium is activating). */
const val HARD_LIMIT_RETRY_TAG: String = "hardLimitRetry"

/*
 * The shared list-state kit (docs/11 § 2.1 reuse-first, § 4 rule of three): what a list shows when it has no rows, in
 * one look (`mobile-design-system` § "List states share one centered look"). `…State` functions fill a list's
 * `PullToRefreshBox` and carry the host's `testTag`, so a pull works from every state; `…Content` functions are the same
 * bodies for a list that shows a state below items of its own (the profile's header and tabs), because a `LazyColumn`
 * cannot stand inside a list item. Copy comes from the host, except where one text serves every list.
 */

/**
 * A list state of the host's own making in a single-item `LazyColumn` tagged [testTag]: centered, and scrollable when
 * it is higher than the list (large text on a low screen).
 */
@Composable
fun ListScrollableState(
    testTag: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag(testTag),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item { content() }
    }
}

/**
 * The **loading** state. For a list of posts pass [showSkeleton]: grey post rows from the top, without a spinner or a
 * visible text. Every other list shows a centered spinner over [message]. [message] is what a screen reader says in both.
 */
@Composable
fun ListLoadingState(
    message: String,
    testTag: String,
    showSkeleton: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (!showSkeleton) {
        ListScrollableState(testTag = testTag, modifier = modifier) { ListLoadingContent(message = message) }
        return
    }
    LazyColumn(modifier = modifier.fillMaxSize().testTag(testTag)) {
        item {
            // As many rows as the tallest screen needs, cut off at the bottom: there is nothing to scroll to.
            Box(Modifier.fillParentMaxSize().clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true)) {
                PostSkeleton(message = message, rows = 12)
            }
        }
    }
}

/** The in-list body of [ListLoadingState]. */
@Composable
fun ListLoadingContent(
    message: String,
    showSkeleton: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (showSkeleton) {
        PostSkeleton(message = message, rows = 5, modifier = modifier)
        return
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

/** Lines of text in the grey rows, so that they look like posts and not like a table. */
private val SKELETON_LINES = listOf(3, 2, 4, 2, 3)

/**
 * Grey shapes with the measures of a [PostCard]; the heights come from its text styles, so they follow the text size.
 * For a screen reader it is one element: [message], in progress.
 */
@Composable
private fun PostSkeleton(
    message: String,
    rows: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier.fillMaxWidth().clearAndSetSemantics {
                text = AnnotatedString(message)
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            },
    ) {
        repeat(rows) { row ->
            val lines = SKELETON_LINES[row % SKELETON_LINES.size]
            Row(
                modifier = Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spacer(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.extraLarge))
                Column(modifier = Modifier.weight(1f)) {
                    SkeletonLine(MaterialTheme.typography.rowMeta, width = 0.5f)
                    Spacer(Modifier.height(1.dp))
                    repeat(lines) { SkeletonLine(MaterialTheme.typography.rowText, width = if (it == lines - 1) 0.6f else 1f) }
                    Spacer(Modifier.height(4.dp))
                    SkeletonLine(MaterialTheme.typography.rowSmall, width = 0.35f)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(41.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(3) { SkeletonBar(Modifier.size(width = 20.dp, height = 16.dp)) }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
    }
}

/** A bar in the middle of a line of [style]. Android enlarges small text more than large text, so the height follows the font size. */
@Composable
private fun SkeletonLine(
    style: TextStyle,
    width: Float,
) {
    val height = with(LocalDensity.current) { style.fontSize.toDp() } * (style.lineHeight.value / style.fontSize.value)
    Box(
        modifier = Modifier.fillMaxWidth(width).height(height),
        contentAlignment = Alignment.Center,
    ) {
        SkeletonBar(Modifier.fillMaxWidth().height(12.dp))
    }
}

@Composable
private fun SkeletonBar(modifier: Modifier) {
    Spacer(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.extraSmall))
}

/**
 * A list without rows: empty, moved elsewhere, not available. See [ListMessageContent] for [message], [icon] and
 * [actions]; as a whole screen the icon stands inside [rings] unless the host says otherwise.
 */
@Composable
fun ListCenteredMessageState(
    message: String,
    testTag: String,
    modifier: Modifier = Modifier,
    icon: DrawableResource? = null,
    rings: Boolean = true,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    ListScrollableState(testTag = testTag, modifier = modifier) {
        ListMessageContent(message = message, icon = icon, rings = rings, actions = actions)
    }
}

/**
 * The in-list body of [ListCenteredMessageState]: the decorative [icon] in a circle (inside two [rings] or not), a bold
 * title, a text, and [actions] ([ListStateButton]) below each other.
 *
 * [message] is the whole copy. Its first sentence is drawn as the title and the rest as the text, and a screen reader
 * hears it in one go. A host with two strings passes the first as [title]. With [announced] it is also read out when it
 * appears, for a message that is the answer to a tap.
 */
@Composable
fun ListMessageContent(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    icon: DrawableResource? = null,
    rings: Boolean = false,
    announced: Boolean = false,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(modifier = modifier.padding(horizontal = 36.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icon != null) StateIcon(icon, rings)
        val top = if (icon == null) 0.dp else 20.dp
        if (title != null) {
            StateTitle(title, Modifier.padding(top = top))
            StateText(message)
        } else {
            Column(
                modifier =
                    Modifier.padding(top = top).clearAndSetSemantics {
                        text = AnnotatedString(message)
                        if (announced) liveRegion = LiveRegionMode.Polite
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                StateTitle(message.substringBefore(". ").removeSuffix("."))
                val rest = message.substringAfter(". ", missingDelimiterValue = "")
                if (rest.isNotEmpty()) StateText(rest)
            }
        }
        if (actions != null) {
            Spacer(Modifier.height(20.dp))
            actions()
        }
    }
}

/** The title of a list state and of the login sheet. */
@Composable
internal fun StateTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.stateTitle,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

/** The text below a [StateTitle]. */
@Composable
internal fun StateText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.rowText,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** The button of a list state. */
@Composable
fun ListStateButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp)) {
        Text(text = text, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** Decorative: a circle of 68 dp, and around it rings of 108 and 152 dp. */
@Composable
private fun StateIcon(
    icon: DrawableResource,
    rings: Boolean,
) {
    val color = MaterialTheme.colorScheme.primaryContainer
    // The shape scale ends at 28 dp, less than half of these.
    val circle = RoundedCornerShape(percent = 50)
    Box(contentAlignment = Alignment.Center) {
        if (rings) {
            Spacer(Modifier.size(152.dp).border(1.5.dp, color, circle))
            Spacer(Modifier.size(108.dp).background(color.copy(alpha = 0.45f), circle).border(1.5.dp, color, circle))
        }
        Box(Modifier.size(68.dp).background(color, circle), contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}

/**
 * The network-**error** state of every list: `signin_error_network` and a "Coba lagi" button firing [onRetry]. A list
 * that needs other copy renders its own [ListCenteredMessageState].
 */
@Composable
fun ListErrorState(
    onRetry: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    ListScrollableState(testTag = testTag, modifier = modifier) {
        ListErrorContent(onRetry = onRetry, rings = true)
    }
}

/** The in-list body of [ListErrorState]. */
@Composable
fun ListErrorContent(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    rings: Boolean = false,
) {
    ListMessageContent(
        message = stringResource(Res.string.signin_error_network),
        modifier = modifier,
        icon = Res.drawable.ic_cloud_off,
        rings = rings,
    ) {
        ListStateButton(text = stringResource(Res.string.cta_retry), onClick = onRetry)
    }
}

/**
 * The soft read-limit banner — a non-blocking `secondaryContainer` surface shown as the first item of a
 * soft-limited feed (the shared [PostFeedList] renders it). Shared by every timeline feed, so it owns its
 * `timeline_limit_soft` copy like [ListErrorState] owns its own. The end-aligned "Aktifkan Premium" text
 * button fires [onActivatePremium] (the feed opens `PaywallRoute(TIMELINE_CAP)`); the read cap is Free-only,
 * so it never reaches a server-Premium reader.
 *
 * While [premiumActivating] (a purchase is confirmed but the server still flagged the soft cap, #517) it
 * renders nothing: the soft cap blocks no reading, so a buyer needs neither the pitch nor a notice. A test
 * composing it with no Koin started passes [premiumActivating] explicitly.
 */
@Composable
fun SoftLimitBanner(
    onActivatePremium: () -> Unit,
    modifier: Modifier = Modifier,
    premiumActivating: Boolean = rememberPremiumActivating(),
) {
    if (premiumActivating) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 4.dp)) {
            Text(
                text = stringResource(Res.string.timeline_limit_soft),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            TextButton(
                onClick = onActivatePremium,
                modifier = Modifier.align(Alignment.End).testTag(SOFT_LIMIT_PREMIUM_TAG),
            ) {
                Text(text = stringResource(Res.string.cta_activate_premium))
            }
        }
    }
}

/**
 * The hard read-limit state of every timeline feed: `timeline_limit_hard` and a filled "Aktifkan Premium" button firing
 * [onActivatePremium] (the feed opens `PaywallRoute(TIMELINE_CAP)`). The read cap is Free-only, so it never reaches a
 * server-Premium reader.
 *
 * While [premiumActivating] (a purchase is confirmed but the server still returned the hard cap, #517) it
 * reads `premium_activating_body` and the button becomes "Coba lagi" firing [onRetry] (the feed's page-1
 * reload), so the buyer re-checks once the webhook lands. A test composing it with no Koin started passes
 * [premiumActivating] explicitly.
 */
@Composable
fun HardLimitState(
    onActivatePremium: () -> Unit,
    onRetry: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    premiumActivating: Boolean = rememberPremiumActivating(),
) {
    ListCenteredMessageState(
        message = stringResource(if (premiumActivating) Res.string.premium_activating_body else Res.string.timeline_limit_hard),
        testTag = testTag,
        modifier = modifier,
        icon = Res.drawable.ic_workspace_premium_filled,
    ) {
        PremiumGateAction(
            premiumActivating = premiumActivating,
            onActivatePremium = onActivatePremium,
            onRetry = onRetry,
            premiumTag = HARD_LIMIT_PREMIUM_TAG,
            retryTag = HARD_LIMIT_RETRY_TAG,
        )
    }
}
