package id.nearyou.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.app_name
import id.nearyou.resources.generated.resources.logo_brand_dark
import id.nearyou.resources.generated.resources.logo_brand_light
import id.nearyou.resources.theme.topBarTitle
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** The height of the top bar, the feed tab row and the bottom bar (without the system bars). */
val BarHeight: Dp = 48.dp

/** Scheme-keyed test tags on [TopBarLogo]: both drawables have the same content description. */
const val TOP_BAR_LOGO_LIGHT_TAG: String = "topBarLogoLight"
const val TOP_BAR_LOGO_DARK_TAG: String = "topBarLogoDark"

/**
 * The one top bar of the app (`mobile-design-system` § "One 48 dp top bar for every screen").
 *
 * [title] is mostly [TopBarTitle] or [TopBarLogo]; a search field or an avatar with a name fits there too. The bar adds
 * the status bar inset only where nothing above it has consumed it, so the same call works on a pushed screen and at the
 * top of a section.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearYouTopBar(
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    centered: Boolean = false,
    title: @Composable () -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    val colors = TopAppBarDefaults.topAppBarColors(containerColor = surface, scrolledContainerColor = surface)
    if (centered) {
        CenterAlignedTopAppBar(title, modifier, navigationIcon, actions, expandedHeight = BarHeight, colors = colors)
    } else {
        TopAppBar(title, modifier, navigationIcon, actions, expandedHeight = BarHeight, colors = colors)
    }
}

/** The text title of a [NearYouTopBar]. */
@Composable
fun TopBarTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.topBarTitle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The brand logo as the title of a centered [NearYouTopBar], and at the top of the side bar. */
@Composable
fun TopBarLogo(height: Dp = 28.dp) {
    val dark = isSystemInDarkTheme()
    Image(
        painter = painterResource(if (dark) Res.drawable.logo_brand_dark else Res.drawable.logo_brand_light),
        contentDescription = stringResource(Res.string.app_name),
        modifier = Modifier.height(height).testTag(if (dark) TOP_BAR_LOGO_DARK_TAG else TOP_BAR_LOGO_LIGHT_TAG),
    )
}
