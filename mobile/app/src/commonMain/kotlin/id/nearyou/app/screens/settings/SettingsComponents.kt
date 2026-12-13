package id.nearyou.app.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_arrow_back
import id.nearyou.resources.generated.resources.ic_chevron_right
import id.nearyou.resources.generated.resources.ic_workspace_premium_filled
import id.nearyou.resources.generated.resources.settings_back_description
import id.nearyou.resources.generated.resources.settings_premium_perk_description
import id.nearyou.resources.theme.premiumBadge
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Shared chrome for the `mobile-settings` pushed-overlay surfaces (Settings, block list, consent). A
 * status-bar-inset top bar with an `arrow_back` affordance + a title — these screens own their Scaffold
 * (root-stack overlays, the `PostDetailScreen` precedent), so the bar applies its own
 * [statusBarsPadding] (2026-06-10 audit, finding 06-#4). All copy via `:shared:resources`.
 */
@Composable
fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painter = painterResource(Res.drawable.ic_arrow_back),
                contentDescription = stringResource(Res.string.settings_back_description),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/**
 * A grouped-list section header (AKUN / PREMIUM / PRIVASI / LAINNYA), per mockup frame 16: `labelMedium`
 * in the primary colour at extra-bold weight (the frame's 12/800, #614).
 */
@Composable
fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
    )
}

/**
 * One settings list row: a leading Material vector [icon], a [title] + optional [subtitle], and a
 * trailing affordance — a chevron (navigational rows), an M3 [Switch] (toggle rows), or nothing. The
 * whole row is tappable: it fires [onClick], or [onSwitchChange] on a toggle row. A disabled row ([enabled] = false — the
 * username proactive cooldown) is not clickable and mutes its title/icon/chevron to the M3 disabled alpha,
 * but keeps [subtitle] at full contrast because there it carries the message (the countdown). No string
 * literal is rendered — all copy arrives as already-resolved `String`s.
 *
 * Mockup frame 16 (#614): the title is semibold; [premiumPerk] adds the ✦ Premium-perk badge (a filled
 * `workspace_premium` in `premiumBadge`) after the title, shown to every tier because it labels the
 * feature, not the viewer; [iconTint] recolours the leading icon (the amber "Perjalanan Premium" glyph);
 * [destructive] draws the icon + title in the error colour ("Keluar", "Hapus Akun").
 *
 * A [SettingsRowTrailing.SwitchControl] row is ONE `toggleable` node with [Role.Switch]: TalkBack/VoiceOver read
 * the title, perk and subtitle with the on/off state in a single stop, and the [Switch] only draws the state.
 */
@Composable
fun SettingsRow(
    icon: DrawableResource,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: SettingsRowTrailing = SettingsRowTrailing.Chevron,
    switchChecked: Boolean = false,
    onSwitchChange: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true,
    premiumPerk: Boolean = false,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    destructive: Boolean = false,
) {
    val alpha = if (enabled) 1f else DISABLED_CONTENT_ALPHA
    val leadingTint = if (destructive) MaterialTheme.colorScheme.error else iconTint
    val titleColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val interaction =
        if (trailing == SettingsRowTrailing.SwitchControl) {
            Modifier.toggleable(
                value = switchChecked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { onSwitchChange?.invoke(it) },
            )
        } else {
            Modifier.clickable(enabled = enabled, onClick = onClick)
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .then(interaction)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // The leading icon is decorative; the row title is the label.
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = leadingTint.copy(alpha = alpha),
            modifier = Modifier.size(24.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = titleColor.copy(alpha = alpha),
                    // fill = false: the badge sits right after a short title, and a long one wraps before it.
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (premiumPerk) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_workspace_premium_filled),
                        contentDescription = stringResource(Res.string.settings_premium_perk_description),
                        tint = MaterialTheme.colorScheme.premiumBadge.copy(alpha = alpha),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        when (trailing) {
            SettingsRowTrailing.Chevron ->
                Icon(
                    painter = painterResource(Res.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    modifier = Modifier.size(24.dp),
                )
            SettingsRowTrailing.SwitchControl ->
                // The row owns the toggle (above); a null callback keeps the Switch out of the a11y tree.
                Switch(
                    checked = switchChecked,
                    onCheckedChange = null,
                    enabled = enabled,
                )
            SettingsRowTrailing.None -> Unit
        }
    }
}

/** The M3 disabled-content alpha. */
private const val DISABLED_CONTENT_ALPHA = 0.38f

/** Which trailing affordance a [SettingsRow] renders. */
enum class SettingsRowTrailing {
    Chevron,
    SwitchControl,
    None,
}

/** A centered single-line message used by the block-list/consent loading-empty-error states. */
@Composable
fun SettingsCenteredMessage(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
}
