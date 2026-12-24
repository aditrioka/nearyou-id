package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import id.nearyou.app.infra.admob.NativeAdContent
import id.nearyou.app.infra.admob.NativeAdStyle
import id.nearyou.app.infra.admob.NativeAdSurface
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.native_ad_label
import org.jetbrains.compose.resources.stringResource

const val NATIVE_AD_CARD_TAG: String = "nativeAdCard"

/**
 * The timeline native ad (mobile-admob-ads-foundation): a flat row with the paddings and the line of a [PostCard], and
 * "Bersponsor" beside its headline (docs/01 § Placement). [NativeAdSurface] draws the ad itself, fenced in
 * `:infra:admob`, so this row never imports a Google SDK type (invariant #16).
 */
@Composable
fun NativeAdCard(
    content: NativeAdContent,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth().testTag(NATIVE_AD_CARD_TAG)) {
        NativeAdSurface(
            content = content,
            style =
                NativeAdStyle(
                    label = stringResource(Res.string.native_ad_label),
                    text = colors.onSurface,
                    accent = colors.primary,
                    outline = colors.outlineVariant,
                    background = colors.background,
                ),
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 6.dp),
        )
        HorizontalDivider(color = colors.surfaceContainerHighest)
    }
}
