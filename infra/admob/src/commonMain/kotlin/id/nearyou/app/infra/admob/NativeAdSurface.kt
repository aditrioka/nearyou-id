package id.nearyou.app.infra.admob

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** What the app decides about the ad's look: the "Bersponsor" [label] and the theme's colors. The measures are a post row's. */
data class NativeAdStyle(
    val label: String,
    val text: Color,
    val accent: Color,
    val outline: Color,
    /** The screen's color, for iOS: a UIKit view shows the system's white or black where it draws nothing. */
    val background: Color,
)

/**
 * The native ad, drawn with platform views: the icon as a 40 dp rounded square, and beside it the headline with the
 * label on one line (a long headline gives way), the body and the call to action as an outlined pill. The Google SDK
 * counts impressions and clicks on views only, so Compose cannot draw these (AdMob policy, design D2). They use the
 * system font.
 *
 * Vendor fencing (invariant #16): only the actuals touch the Google types. When [content]'s handle is not a live
 * platform ad (a test's fake), the same views show without the SDK around them.
 */
@Composable
expect fun NativeAdSurface(
    content: NativeAdContent,
    style: NativeAdStyle,
    modifier: Modifier,
)
