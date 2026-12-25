package id.nearyou.app.screens.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.ui.components.LoadMoreOnScrollEnd
import id.nearyou.app.ui.components.localTimeLabel
import id.nearyou.app.ui.components.relativeDayLabel
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_message_own
import id.nearyou.resources.generated.resources.chat_message_read
import id.nearyou.resources.generated.resources.chat_message_redacted
import id.nearyou.resources.generated.resources.ic_done_all
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/**
 * The frame-5 message list of [ChatThreadScreen]'s Content state: the message groups ([endsMessageGroup]) plus a day chip
 * heading each day, the #565 tail follow and the load-older trigger. [clock] is the day chips' "today" (the screen's test
 * seam).
 *
 * The list is reversed: item 0 is the newest message and stands at the bottom. A reversed list keeps its bottom edge when
 * its height changes, so the keyboard moves the messages up instead of covering the newest one, and an older page is
 * added at the far end, where it cannot move the reader. A short thread still starts at the top.
 */
@Composable
internal fun ChatMessageList(
    rows: List<ChatMessageRow>,
    clock: Clock,
    onLoadOlder: () -> Unit,
    onReportMessage: (String) -> Unit,
    onOpenSharedPost: (postId: String, snapshot: EmbeddedPostSnapshot) -> Unit,
) {
    val listState = rememberLazyListState()
    // #565: follow the newest message only when it changes (an own send, a realtime inbound, a resync), never when an
    // older page lands. Both values are saveable: a config change (the VM keeps its rows) keeps the reader's place. After
    // process death the new VM reloads only the newest page, so the rows come back fewer than saved, and the stale
    // restored position is dropped for the newest message.
    var followedId by rememberSaveable { mutableStateOf<String?>(null) }
    var followedCount by rememberSaveable { mutableIntStateOf(0) }
    // Per composition (never saved): load-older waits until a restored position is reconciled.
    var positioned by remember { mutableStateOf(false) }
    val newestId = rows.lastOrNull()?.id
    LaunchedEffect(newestId, rows.size) {
        val shrank = rows.size < followedCount
        followedCount = rows.size
        if (newestId == null) return@LaunchedEffect
        when {
            followedId == null || shrank -> listState.scrollToItem(0)
            newestId != followedId -> listState.animateScrollToItem(0)
        }
        followedId = newestId
        positioned = true
    }
    // Load-older when the oldest loaded message comes into view.
    if (positioned) LoadMoreOnScrollEnd(listState = listState, threshold = 0, onLoadMore = onLoadOlder)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(CHAT_THREAD_LIST_TAG),
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Top),
    ) {
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            // Realtime/optimistic rows fade in (mobile-design-system motion). No placement animation: a reversed list counts
            // from its bottom, so each height change (the keyboard) would throw the rows of a short thread up and back.
            item(key = row.id, contentType = "message") {
                MessageBubble(
                    row = row,
                    endsGroup = endsMessageGroup(row, newer = rows.getOrNull(i + 1)),
                    onReport = onReportMessage,
                    onOpenSharedPost = onOpenSharedPost,
                    modifier = Modifier.animateItem(placementSpec = null),
                )
            }
            // The day chip (the VM's ChatMessageRow.startsDay) is its OWN keyed item above the row, so a chip that appears
            // with an older page does not make the reader's row higher.
            if (row.startsDay) {
                item(key = "day-" + row.id, contentType = "dayChip") {
                    DayChip(instantIso = row.createdAtIso, clock = clock, modifier = Modifier.animateItem(placementSpec = null))
                }
            }
        }
    }
}

/**
 * The frame-5 day chip: the [relativeDayLabel] of [instantIso] ("Hari ini", "Kemarin", or the date in the device time
 * zone), relative to [clock]'s now.
 */
@Composable
private fun DayChip(
    instantIso: String,
    clock: Clock,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(9.dp)) {
            Text(
                text = relativeDayLabel(instantIso, clock.now()),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp).testTag(CHAT_THREAD_DAY_CHIP_TAG),
            )
        }
    }
}

/** A bubble may take this much of the list's width, so the other side always stays free. */
private const val BUBBLE_MAX_WIDTH = 0.76f

/** One message. [endsGroup] draws the time below the bubble and gives it the small corner on the sender's side. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    row: ChatMessageRow,
    endsGroup: Boolean,
    onReport: (String) -> Unit,
    onOpenSharedPost: (postId: String, snapshot: EmbeddedPostSnapshot) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    // Frame 5: own = primaryContainer, received (and the redacted placeholder) = surfaceContainerHigh.
    val ownBubble = row.isOwn && !row.isRedacted
    val bubbleColor = if (ownBubble) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val onBubbleColor = if (ownBubble) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    // The side and the color say who wrote a message; a screen reader hears it from each part of an own bubble.
    // Merged, because the card of a deleted post is no button and its texts would be read without the state.
    val ownLabel = stringResource(Res.string.chat_message_own)
    val author = if (row.isOwn) Modifier.semantics(mergeDescendants = true) { stateDescription = ownLabel } else Modifier
    val reportLabel = stringResource(Res.string.profile_report_action)
    val tail = if (endsGroup) 5.dp else 18.dp
    val bubbleShape =
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = 18.dp,
            bottomEnd = if (row.isOwn) tail else 18.dp,
            bottomStart = if (row.isOwn) 18.dp else tail,
        )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        horizontalAlignment = if (row.isOwn) Alignment.End else Alignment.Start,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(BUBBLE_MAX_WIDTH),
            contentAlignment = if (row.isOwn) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Surface(
                color = bubbleColor,
                shape = bubbleShape,
                // Long-press opens the "Laporkan" menu — ONLY for a reportable (other-party, non-redacted)
                // message. The gate is `row.isReportable`; `senderId` never reaches this row (PII discipline).
                modifier =
                    if (row.isReportable) {
                        // A tap does nothing for a finger, yet a screen reader announces it: there it opens the same menu.
                        Modifier
                            .semantics {
                                onClick(reportLabel) {
                                    menuExpanded = true
                                    true
                                }
                            }.combinedClickable(
                                onClick = {},
                                onLongClickLabel = reportLabel,
                                onLongClick = { menuExpanded = true },
                            )
                    } else {
                        Modifier
                    },
            ) {
                Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)) {
                    if (row.isRedacted) {
                        // Redaction precedence (design D9): the placeholder replaces BOTH the text and the
                        // context card. The row projection already nulled the embed fields when redacted.
                        Text(
                            text = stringResource(Res.string.chat_message_redacted),
                            style = MaterialTheme.typography.rowText,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = author.testTag(CHAT_THREAD_REDACTED_TAG),
                        )
                    } else {
                        // chat-embedded-posts: the shared-post context card (embed-only or content+embed), drawn
                        // ABOVE the message text as in frame 5.
                        // embeddedPostId == null + a present snapshot = the source post was deleted (hard, soft
                        // or in this session: "Post ini sudah dihapus", not tappable). Tapping a live card
                        // navigates to its detail.
                        row.embeddedPostSnapshot?.let { snapshot ->
                            EmbeddedPostCard(
                                snapshot = snapshot,
                                isDeleted = row.embeddedPostId == null,
                                editedSinceShared = row.editedSinceShared,
                                onTap = { row.embeddedPostId?.let { id -> onOpenSharedPost(id, snapshot) } },
                                modifier = author,
                            )
                        }
                        if (!row.content.isNullOrEmpty()) {
                            Text(
                                text = row.content,
                                style = MaterialTheme.typography.rowText,
                                color = onBubbleColor,
                                modifier = if (row.embeddedPostSnapshot == null) author else author.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
            if (row.isReportable) {
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(reportLabel) },
                        onClick = {
                            menuExpanded = false
                            onReport(row.id)
                        },
                        modifier = Modifier.testTag(CHAT_MESSAGE_REPORT_ITEM_TAG),
                    )
                }
            }
        }
        if (endsGroup) GroupTime(createdAtIso = row.createdAtIso, isRead = row.isRead)
    }
}

/** The one time of a message group ("09.12"), below its last bubble; the done_all tick after it when the partner read it. */
@Composable
private fun GroupTime(
    createdAtIso: String,
    isRead: Boolean,
) {
    val time = localTimeLabel(createdAtIso) ?: return
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            modifier = Modifier.testTag(CHAT_THREAD_MESSAGE_TIME_TAG),
        )
        if (isRead) {
            Icon(
                painter = painterResource(Res.drawable.ic_done_all),
                contentDescription = stringResource(Res.string.chat_message_read),
                tint = color,
                modifier = Modifier.size(14.dp).testTag(CHAT_THREAD_MESSAGE_READ_TAG),
            )
        }
    }
}
