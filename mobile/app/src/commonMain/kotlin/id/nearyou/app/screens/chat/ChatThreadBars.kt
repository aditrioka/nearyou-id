package id.nearyou.app.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PremiumBadgeIcon
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.chat_account_deleted
import id.nearyou.resources.generated.resources.chat_error_too_long
import id.nearyou.resources.generated.resources.chat_menu_view_profile
import id.nearyou.resources.generated.resources.chat_send
import id.nearyou.resources.generated.resources.chat_send_blocked
import id.nearyou.resources.generated.resources.chat_thread_input_placeholder
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.ic_action_clear
import id.nearyou.resources.generated.resources.ic_more_vert
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.ic_send_filled
import id.nearyou.resources.generated.resources.post_card_handle
import id.nearyou.resources.generated.resources.profile_actions_menu_description
import id.nearyou.resources.generated.resources.profile_block_action
import id.nearyou.resources.generated.resources.profile_report_action
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.theme.locationPin
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The frame-5 partner header: an M3 TopAppBar (its own status-bar inset — this overlay owns its Scaffold, 06-#4)
 * with the shared back arrow, then the partner [LetterAvatar] (32dp) + bold display name and [PremiumBadgeIcon]
 * over the subtitle: the pin and the partner's [ThreadHeader.city] when there is one (frame 5 `.st`, no distance), else
 * the `@username`. The deleted / shadow-banned mask ([isMaskedPartner]: the backend `akun_dihapus` placeholder, or a
 * blank name) renders the `chat_account_deleted` label with no subtitle and no badge.
 *
 * While [ThreadHeader.hasMenu] is set, the actions slot holds the profile's kebab ("Opsi lainnya") with "Lihat profil",
 * "Blokir @username" and "Laporkan" (`chat-thread-header-menu`); [reportOnly] leaves only "Laporkan" after a block.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatThreadTopBar(
    header: ThreadHeader,
    reportOnly: Boolean,
    onBack: () -> Unit,
    onViewProfile: () -> Unit,
    onBlock: () -> Unit,
    onReport: () -> Unit,
) {
    val masked = isMaskedPartner(header.username, header.displayName)
    val name = if (masked) stringResource(Res.string.chat_account_deleted) else header.displayName
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LetterAvatar(displayName = name, username = header.username, modifier = Modifier.size(32.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (header.isPremium && !masked) PremiumBadgeIcon(modifier = Modifier.testTag(CHAT_THREAD_PREMIUM_BADGE_TAG))
                    }
                    if (!masked) ChatThreadSubtitle(username = header.username, city = header.city)
                }
            }
        },
        navigationIcon = { BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(CHAT_THREAD_BACK_TAG)) },
        actions = {
            if (header.hasMenu) {
                ChatThreadMenu(
                    username = header.username,
                    reportOnly = reportOnly,
                    onViewProfile = onViewProfile,
                    onBlock = onBlock,
                    onReport = onReport,
                )
            }
        },
    )
}

/** Frame 5 `.st`: a 13dp filled pin in `locationPin`, 4dp gap, the city in `bodySmall`; the handle when no city. */
@Composable
private fun ChatThreadSubtitle(
    username: String,
    city: String?,
) {
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    if (city == null) {
        Text(
            text = stringResource(Res.string.post_card_handle, username),
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag(CHAT_THREAD_CITY_TAG),
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_post_location),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.locationPin,
            modifier = Modifier.size(13.dp),
        )
        Text(text = city, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The profile's kebab, reused (`ProfileActionsMenu` posture): the flag is local, the actions are the caller's. */
@Composable
private fun ChatThreadMenu(
    username: String,
    reportOnly: Boolean,
    onViewProfile: () -> Unit,
    onBlock: () -> Unit,
    onReport: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.testTag(CHAT_THREAD_MENU_TAG)) {
            Icon(
                painter = painterResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.profile_actions_menu_description),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (!reportOnly) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.chat_menu_view_profile)) },
                    onClick = {
                        expanded = false
                        onViewProfile()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.profile_block_action, username)) },
                    onClick = {
                        expanded = false
                        onBlock()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.profile_report_action)) },
                onClick = {
                    expanded = false
                    onReport()
                },
            )
        }
    }
}

@Composable
internal fun SendBlockedBanner() {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(Res.string.chat_send_blocked),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(CHAT_THREAD_BLOCKED_BANNER_TAG),
        )
    }
}

/** A failed send (transport / 5xx): the connectivity copy + a retry that re-sends the kept input. */
@Composable
internal fun SendRetryBanner(
    canRetry: Boolean,
    onRetry: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().testTag(CHAT_THREAD_RETRY_BANNER_TAG),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.signin_error_network),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            TextButton(onClick = onRetry, enabled = canRetry, modifier = Modifier.testTag(CHAT_THREAD_RETRY_TAG)) {
                Text(text = stringResource(Res.string.cta_retry))
            }
        }
    }
}

/** The over-limit input hint (> 2000 code points) — send is already disabled; this says why. */
@Composable
internal fun TooLongHint() {
    Text(
        text = stringResource(Res.string.chat_error_too_long),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag(CHAT_THREAD_TOO_LONG_TAG),
    )
}

@Composable
internal fun PendingEmbedPreview(
    snapshot: EmbeddedPostSnapshot,
    onDismiss: () -> Unit,
) {
    // Frame 5 `.chatinput.column`: 10dp top / 12dp side inset; the input row's own 10dp top padding is the 10dp gap.
    Box(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp).testTag(CHAT_THREAD_PENDING_EMBED_TAG)) {
        EmbeddedPostCard(snapshot = snapshot, isDeleted = false, editedSinceShared = false, onTap = null)
        val description = stringResource(Res.string.cta_close)
        // `.rp-close`: a 24dp surfaceContainerHigh circle 6dp in from the top-end corner, inside a 48dp touch target
        // (the offset centres the target on the circle).
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = description }
                    .testTag(CHAT_THREAD_PENDING_EMBED_CLOSE_TAG),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(24.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_action_clear),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun ChatInputBar(
    input: String,
    onInputChange: (String) -> Unit,
    canSend: Boolean,
    sending: Boolean,
    onSend: () -> Unit,
) {
    // Frame 5 input row (the frame-7 composer idiom, PostDetailComposer): a borderless surfaceContainerHigh pill
    // field + a filled circular send button, 10dp apart, 12/10 padding.
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = input,
            onValueChange = onInputChange,
            placeholder = { Text(text = stringResource(Res.string.chat_thread_input_placeholder)) },
            // Bounded: a long draft scrolls inside the field instead of growing the bottom bar over the thread.
            maxLines = 5,
            shape = MaterialTheme.shapes.extraLarge,
            colors =
                TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            modifier = Modifier.weight(1f).testTag(CHAT_THREAD_INPUT_TAG),
        )
        FilledIconButton(
            onClick = onSend,
            enabled = canSend && !sending,
            modifier = Modifier.size(48.dp).testTag(CHAT_THREAD_SEND_TAG),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_send_filled),
                contentDescription = stringResource(Res.string.chat_send),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
