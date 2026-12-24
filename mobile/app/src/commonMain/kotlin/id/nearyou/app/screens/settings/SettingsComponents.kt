package id.nearyou.app.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_chevron_right
import id.nearyou.resources.generated.resources.ic_workspace_premium_filled
import id.nearyou.resources.generated.resources.settings_premium_perk_description
import id.nearyou.resources.theme.premiumBadge
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The top bar of Pengaturan, of the pages it opens and of the appeal page: the shared 48 dp bar with a back button and
 * a text title, and a thin line below it because the page scrolls under a bar of the same color.
 */
@Composable
fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column {
        NearYouTopBar(
            navigationIcon = { BackNavigationIcon(onBack = onBack) },
            actions = actions,
            title = { TopBarTitle(title) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
    }
}

/** A thin line between groups of rows. */
@Composable
fun SettingsSectionLine() {
    HorizontalDivider(modifier = Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest)
}

/** The heading of a group of rows ("Akun", "Premium", "Privasi", "Lainnya"). Every group but the [first] has a line above it. */
@Composable
fun SettingsSectionHeader(
    text: String,
    first: Boolean = false,
) {
    if (!first) SettingsSectionLine()
    Text(
        text = text,
        style = MaterialTheme.typography.rowSmall.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = if (first) 10.dp else 12.dp, end = 16.dp, bottom = 6.dp)
                .semantics { heading() },
    )
}

/**
 * The small button of these pages: "Simpan" in the bar ([filled]), "Buka blokir" and "Salin kode" in a row. 36 dp high
 * and higher only with larger text; the touch target stays 48 dp (so not heightIn, which that target would fill).
 */
@Composable
fun SettingsPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
) {
    val sized = modifier.height(with(LocalDensity.current) { 36.sp.toDp() }.coerceAtLeast(36.dp))
    val padding = PaddingValues(horizontal = 16.dp)
    val label: @Composable RowScope.() -> Unit = { Text(text = text, fontWeight = FontWeight.Bold, maxLines = 1) }
    if (filled) {
        Button(onClick = onClick, modifier = sized, enabled = enabled, contentPadding = padding, content = label)
    } else {
        OutlinedButton(onClick = onClick, modifier = sized, enabled = enabled, contentPadding = padding, content = label)
    }
}

/**
 * One settings list row, at least 48 dp high: a leading Material vector [icon] (or none), a [title] + optional [subtitle], and a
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
    icon: DrawableResource?,
    title: String,
    onClick: () -> Unit = {},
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
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // The leading icon is decorative; the row title is the label.
        if (icon != null) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = leadingTint.copy(alpha = alpha),
                modifier = Modifier.size(22.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.rowText.copy(fontWeight = FontWeight.SemiBold),
                    color = titleColor.copy(alpha = alpha),
                    // fill = false: the badge sits right after a short title, and a long one wraps before it.
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (premiumPerk) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_workspace_premium_filled),
                        contentDescription = stringResource(Res.string.settings_premium_perk_description),
                        tint = MaterialTheme.colorScheme.premiumBadge.copy(alpha = alpha),
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.rowSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        when (trailing) {
            SettingsRowTrailing.Chevron ->
                Icon(
                    painter = painterResource(Res.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    modifier = Modifier.size(20.dp),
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
