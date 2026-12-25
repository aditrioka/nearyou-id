package id.nearyou.app.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.PillTextField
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
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** The two header lines need 35 dp at normal text and the bar is 48 dp at every size, so they stop growing here. */
private const val HEADER_MAX_FONT_SCALE = 1.35f

/**
 * The frame-5 partner header: the shared [NearYouTopBar] with the back arrow, then the partner [LetterAvatar] (32dp) +
 * bold display name and [PremiumBadgeIcon] over the subtitle: the pin and the partner's [ThreadHeader.city] when there is
 * one (no distance), else the `@username`. The deleted / shadow-banned mask ([isMaskedPartner]: the backend
 * `akun_dihapus` placeholder, or a blank name) renders the `chat_account_deleted` label with no subtitle and no badge.
 *
 * While [ThreadHeader.hasMenu] is set, the actions slot holds the profile's kebab ("Opsi lainnya") with "Lihat profil",
 * "Blokir @username" and "Laporkan" (`chat-thread-header-menu`); [reportOnly] leaves only "Laporkan" after a block.
 */
@Composable
internal fun ChatThreadTopBar(
    header: ThreadHeader,
    reportOnly: Boolean,
    onBack: (() -> Unit)?,
    onViewProfile: () -> Unit,
    onBlock: () -> Unit,
    onReport: () -> Unit,
) {
    val masked = isMaskedPartner(header.username, header.displayName)
    val name = if (masked) stringResource(Res.string.chat_account_deleted) else header.displayName
    Column {
        NearYouTopBar(
            modifier = Modifier.testTag(CHAT_THREAD_TOP_BAR_TAG),
            navigationIcon = {
                if (onBack != null) BackNavigationIcon(onBack = onBack, modifier = Modifier.testTag(CHAT_THREAD_BACK_TAG))
            },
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
        ) {
            val density = LocalDensity.current
            val capped = Density(density.density, minOf(density.fontScale, HEADER_MAX_FONT_SCALE))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LetterAvatar(displayName = name, username = header.username, modifier = Modifier.size(32.dp))
                CompositionLocalProvider(LocalDensity provides capped) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = name,
                                style = MaterialTheme.typography.rowText,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (header.isPremium && !masked) {
                                PremiumBadgeIcon(modifier = Modifier.testTag(CHAT_THREAD_PREMIUM_BADGE_TAG), size = 14.dp)
                            }
                        }
                        if (!masked) ChatThreadSubtitle(username = header.username, city = header.city)
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/** The header's second line: a 12dp filled pin in `locationPin` and the city, or the handle when there is no city. */
@Composable
private fun ChatThreadSubtitle(
    username: String,
    city: String?,
) {
    val style = MaterialTheme.typography.bodySmall.copy(lineHeight = 15.sp)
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
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.testTag(CHAT_THREAD_CITY_TAG),
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_post_location),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.locationPin,
            modifier = Modifier.size(12.dp),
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
    // 10dp top / 12dp side inset; the input's own 4dp top padding is the gap below.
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

/** The frame-5 input: one pill with the send button inside it, at its lower end while the draft has several lines. */
@Composable
internal fun ChatInputBar(
    input: String,
    onInputChange: (String) -> Unit,
    canSend: Boolean,
    sending: Boolean,
    onSend: () -> Unit,
) {
    PillTextField(
        value = input,
        onValueChange = onInputChange,
        placeholder = stringResource(Res.string.chat_thread_input_placeholder),
        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 6.dp).testTag(CHAT_THREAD_INPUT_TAG),
        // Bounded: a long draft scrolls inside the field instead of growing the bottom bar over the thread.
        maxLines = 5,
        leading = { Spacer(Modifier.width(14.dp)) },
        trailing = {
            IconButton(
                onClick = onSend,
                enabled = canSend && !sending,
                colors =
                    IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                modifier = Modifier.align(Alignment.Bottom).size(48.dp).testTag(CHAT_THREAD_SEND_TAG),
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_send_filled),
                    contentDescription = stringResource(Res.string.chat_send),
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}
