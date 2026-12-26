package id.nearyou.app.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_expand_more
import id.nearyou.resources.generated.resources.radius_change_cd
import id.nearyou.resources.generated.resources.radius_value_km
import id.nearyou.resources.generated.resources.tab_following
import id.nearyou.resources.generated.resources.tab_global
import id.nearyou.resources.generated.resources.tab_nearby
import id.nearyou.resources.theme.feedTab
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Test tag on the row, which scrolls sideways when its labels do not fit. */
const val HOME_FEED_TAB_ROW_TAG: String = "homeFeedTabRow"

/** Test tag on the line below the open tab. */
const val HOME_FEED_TAB_LINE_TAG: String = "homeFeedTabLine"

private val TabPadding = 12.dp
private val UnderlineOverhang = 2.dp
private val UnderlineHeight = 3.dp

/**
 * The Sekitar / Mengikuti / Global tab row, shared with the guest home (`mobile-home-tab-host` § "The feed tab row names
 * the radius and fits its labels"). [radiusKm] follows the Sekitar label; null shows the label alone. [position] is
 * where the pager stands, for the underline.
 *
 * Not Material's `PrimaryTabRow`: "Sekitar 100 km" does not fit a third of a small phone.
 */
@Composable
internal fun HomeFeedTabRow(
    selected: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    radiusKm: Int? = null,
    position: () -> Float = { selected.ordinal.toFloat() },
) {
    val requesters = remember { Tab.entries.map { BringIntoViewRequester() } }
    LaunchedEffect(selected, radiusKm) { requesters[selected.ordinal].bringIntoView() }
    Box(modifier = modifier.fillMaxWidth().height(BarHeight).background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = MaterialTheme.colorScheme.surfaceContainerHighest)
        TabLayout(
            position = position,
            modifier =
                Modifier.fillMaxWidth().testTag(HOME_FEED_TAB_ROW_TAG).horizontalScroll(rememberScrollState()).selectableGroup(),
        ) {
            Tab.entries.forEach { tab ->
                FeedTab(
                    tab = tab,
                    selected = tab == selected,
                    onSelect = { onSelect(tab) },
                    radiusKm = radiusKm.takeIf { tab == Tab.Nearby },
                    modifier = Modifier.bringIntoViewRequester(requesters[tab.ordinal]),
                )
            }
            Box(Modifier.testTag(HOME_FEED_TAB_LINE_TAG).background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun FeedTab(
    tab: Tab,
    selected: Boolean,
    onSelect: () -> Unit,
    radiusKm: Int?,
    modifier: Modifier,
) {
    val label =
        when (tab) {
            Tab.Nearby -> Res.string.tab_nearby
            Tab.Following -> Res.string.tab_following
            Tab.Global -> Res.string.tab_global
        }
    val changeRadius = stringResource(Res.string.radius_change_cd).takeIf { selected && radiusKm != null }
    Row(
        modifier =
            modifier
                .fillMaxHeight()
                .selectable(selected = selected, onClick = onSelect, role = Role.Tab)
                .semantics { if (changeRadius != null) onClick(label = changeRadius, action = null) }
                .padding(horizontal = TabPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.feedTab,
            color = MaterialTheme.colorScheme.run { if (selected) onSurface else onSurfaceVariant },
            fontWeight = FontWeight.Bold.takeIf { selected },
            maxLines = 1,
            softWrap = false,
        )
        if (radiusKm != null) {
            Text(
                text = stringResource(Res.string.radius_value_km, radiusKm),
                modifier = Modifier.padding(start = 5.dp),
                style = MaterialTheme.typography.feedTab,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                painter = painterResource(Res.drawable.ic_expand_more),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Places the tabs side by side and the last child, the underline, below the label at [position]. */
@Composable
private fun TabLayout(
    position: () -> Float,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val height = constraints.maxHeight
        val tabs = measurables.dropLast(1)
        val contents = tabs.map { it.maxIntrinsicWidth(height) }
        // The horizontal scroll passes the row's own width on as the minimum.
        val widths = tabWidths(contents, constraints.minWidth)
        val placed = tabs.mapIndexed { i, tab -> tab.measure(Constraints.fixed(widths[i], height)) }
        val starts = widths.runningFold(0, Int::plus)

        // The underline moves between the two tabs that the pager stands between.
        val at = position().coerceIn(0f, tabs.lastIndex.toFloat())
        val from = at.toInt()
        val to = minOf(from + 1, tabs.lastIndex)

        fun lineWidth(i: Int) = contents[i] - 2 * (TabPadding - UnderlineOverhang).roundToPx()

        fun between(value: (Int) -> Float) = (value(from) + (value(to) - value(from)) * (at - from)).roundToInt()
        val underline =
            measurables.last().measure(Constraints.fixed(between { lineWidth(it).toFloat() }, UnderlineHeight.roundToPx()))
        layout(starts.last(), height) {
            placed.forEachIndexed { i, tab -> tab.place(starts[i], 0) }
            underline.place(between { starts[it] + (widths[it] - lineWidth(it)) / 2f }, height - underline.height)
        }
    }
}

/**
 * Shares [available] among the tabs, Sekitar 1.35 times as wide as the others, and none narrower than its content. When the
 * contents do not fit together, each gets its content's width.
 */
internal fun tabWidths(
    contents: List<Int>,
    available: Int,
): List<Int> {
    if (contents.sum() >= available) return contents
    val shares = listOf(1.35, 1.0, 1.0)
    val fixed = mutableSetOf<Int>()
    while (true) {
        val free = available - fixed.sumOf { contents[it] }
        val open = contents.indices - fixed
        val unit = free / open.sumOf { shares[it] }
        val tooWide = open.filter { contents[it] > unit * shares[it] }
        if (tooWide.isEmpty()) return contents.indices.map { if (it in fixed) contents[it] else (unit * shares[it]).toInt() }
        fixed += tooWide
    }
}
