package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import id.nearyou.distance.DistanceRenderer
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.post_card_meta_separator
import id.nearyou.resources.generated.resources.post_edit_edited_label
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the dot between two parts. It is drawn only and has no text for screen readers. */
const val POST_META_SEPARATOR_TAG: String = "postMetaSeparator"

/** Less room than this shows no more than "@a…", so the handle is left out. */
private val MIN_HANDLE_WIDTH = 48.dp

/**
 * The author on one line, shared by every post (docs/11 § 4 rule of three: [PostCard], the chat shared-post card and
 * the search result card) and by reply rows, which pass no [username]: bold name, Premium badge, `@handle`, `· 5 mnt`
 * ([relativeAgeLabel], ticking once a minute). When the line is too short the handle gives way first, then the name;
 * badge and age always show in full. Weights in a `Row` cannot say that, hence the [Layout]. The chat shared-post card
 * leaves [authorIsPremium] false: its snapshot does not carry the flag.
 */
@Composable
internal fun PostIdentityText(
    displayName: String,
    username: String?,
    createdAtIso: String,
    modifier: Modifier = Modifier,
    authorIsPremium: Boolean = false,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.rowMeta
    Layout(
        modifier = modifier,
        content = {
            NameText(displayName)
            if (authorIsPremium) PremiumBadgeIcon() else Spacer(Modifier)
            if (username != null) {
                Text(
                    stringResource(Res.string.post_card_handle, username),
                    style = style,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Spacer(Modifier)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Separator(style)
                Text(text = relativeAgeLabel(createdAtIso), style = style, color = muted, maxLines = 1)
            }
        },
    ) { (name, badge, handle, age), constraints ->
        val gap = 4.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val fixed = listOf(badge, age).map { it.measure(loose) }
        // The name may have everything the badge and the age leave; the handle gets the rest.
        val room = (constraints.maxWidth - fixed.sumOf { if (it.width > 0) it.width + gap else 0 }).coerceAtLeast(0)
        val shownName = name.measure(loose.copy(maxWidth = room))
        val handleRoom = room - shownName.width - gap
        val shownHandle = if (handleRoom >= MIN_HANDLE_WIDTH.roundToPx()) handle.measure(loose.copy(maxWidth = handleRoom)) else null
        val line = listOfNotNull(shownName, fixed[0], shownHandle, fixed[1]).filter { it.width > 0 }
        val width = line.sumOf { it.width } + gap * (line.size - 1)
        val height = line.maxOf { it.height }
        layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), height) {
            var x = 0
            line.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}

@Composable
private fun NameText(
    displayName: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = displayName,
        style = MaterialTheme.typography.rowText,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Decorative. VoiceOver reads at most five texts of a card, so it stays out of the accessibility tree. */
@Composable
private fun Separator(style: TextStyle) {
    Text(
        text = stringResource(Res.string.post_card_meta_separator),
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clearAndSetSemantics { testTag = POST_META_SEPARATOR_TAG },
    )
}

/**
 * The author's bold display name with the Premium badge right after it (`content-author-premium`), for the headers that
 * have the handle on a line of its own: post detail and [UserRow]. A long name is shortened; the badge keeps its place.
 */
@Composable
internal fun AuthorNameLine(
    displayName: String,
    isPremium: Boolean,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        NameText(displayName, Modifier.weight(1f, fill = false))
        if (isPremium) PremiumBadgeIcon()
    }
}

/**
 * The post's location line, shared by [PostCard] and the chat shared-post card: the coral pin, the city (when not
 * blank), the distance via `DistanceRenderer` (when [distanceM] is non-null) and "Diedit 5 menit lalu" (when [editedAt]
 * is non-null). Without a city and a distance there is no pin; without all three, no line. Coordinates never reach it
 * (fuzzed display only).
 *
 * It wraps at large text. A part that starts a line leaves its dot out, which a `FlowRow` cannot do, hence the [Layout].
 */
@Composable
internal fun PostLocationMeta(
    cityName: String,
    distanceM: Double?,
    modifier: Modifier = Modifier,
    editedAt: String? = null,
) {
    val places = listOfNotNull(cityName.takeIf { it.isNotBlank() }, distanceM?.let(DistanceRenderer::render))
    if (places.isEmpty() && editedAt == null) return
    val style = MaterialTheme.typography.rowSmall
    Layout(
        modifier = modifier,
        content = {
            // Dot and part in pairs, also for the first part, which never shows its dot.
            places.forEachIndexed { index, place ->
                Separator(style)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (index == 0) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_post_location),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.locationPin,
                            modifier = Modifier.size(14.dp).testTag(POST_CARD_PIN_TAG),
                        )
                    }
                    Text(text = place, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (editedAt != null) {
                Separator(style)
                Text(
                    text = stringResource(Res.string.post_edit_edited_label, relativeAgeLabel(editedAt, form = RelativeAgeForm.SENTENCE)),
                    style = style,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag(POST_CARD_EDITED_LABEL_TAG),
                )
            }
        },
    ) { measurables, constraints ->
        val gap = 4.dp.roundToPx()
        val placed = mutableListOf<Pair<Placeable, IntOffset>>()
        var x = 0
        var top = 0
        var bottom = 0
        var width = 0
        measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }.chunked(2) { (dot, part) ->
            val afterDot = x + gap + dot.width + gap
            if (x > 0 && afterDot + part.width <= constraints.maxWidth) {
                placed += dot to IntOffset(x + gap, top)
                x = afterDot
            } else {
                x = 0
                top = bottom
            }
            placed += part to IntOffset(x, top)
            x += part.width
            bottom = maxOf(bottom, top + part.height)
            width = maxOf(width, x)
        }
        layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), bottom.coerceAtLeast(constraints.minHeight)) {
            placed.forEach { (item, offset) -> item.placeRelative(offset) }
        }
    }
}
