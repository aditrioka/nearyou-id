package id.nearyou.app.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_mode_comment
import id.nearyou.resources.generated.resources.ic_nav_profile_filled
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.onboarding_chat_sample_1
import id.nearyou.resources.generated.resources.onboarding_chat_sample_2
import id.nearyou.resources.generated.resources.onboarding_chat_sample_3
import id.nearyou.resources.generated.resources.onboarding_location_min_distance
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.locationPinContainer
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

// The pictures of the intro slides (mockup frames 10–12). Decorative: SlidePage hides them from screen readers.

private val ART_SIZE = 224.dp

/** Frame 10: posts around the viewer's pin. */
@Composable
internal fun NearbyArt() {
    val colors = MaterialTheme.colorScheme
    Box(modifier = Modifier.size(ART_SIZE), contentAlignment = Alignment.Center) {
        Box(Modifier.size(ART_SIZE).border(2.dp, colors.outlineVariant.copy(alpha = 0.6f), CircleShape))
        Box(Modifier.size(152.dp).border(2.dp, colors.primaryContainer, CircleShape))
        Box(Modifier.size(80.dp).background(colors.primaryContainer.copy(alpha = 0.5f), CircleShape))
        Pin()
        PostMarker(28.dp, colors.tertiaryContainer, colors.onTertiaryContainer, Modifier.align(Alignment.TopStart).offset(150.dp, 18.dp))
        PostMarker(28.dp, colors.primaryContainer, colors.onPrimaryContainer, Modifier.align(Alignment.TopStart).offset(26.dp, 164.dp))
        PostMarker(24.dp, colors.secondaryContainer, colors.onSecondaryContainer, Modifier.align(Alignment.TopStart).offset(4.dp, 86.dp))
    }
}

@Composable
private fun PostMarker(
    size: Dp,
    container: Color,
    content: Color,
    modifier: Modifier,
) {
    val iconSize = if (size < 28.dp) 14.dp else 16.dp
    Box(modifier = modifier.size(size).background(container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(Res.drawable.ic_mode_comment), contentDescription = null, tint = content, modifier = Modifier.size(iconSize))
    }
}

/** Frame 11: the shown pin beside the real position, with the smallest distance the app shows. */
@Composable
internal fun LocationArt() {
    val colors = MaterialTheme.colorScheme
    val ring = colors.outline.copy(alpha = 0.7f)
    Box(modifier = Modifier.size(ART_SIZE), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(ART_SIZE).drawBehind {
                val stroke = 2.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(3 * stroke, 3 * stroke))
                drawCircle(ring, radius = (size.minDimension - stroke) / 2, style = Stroke(stroke, pathEffect = dash))
            },
        )
        Box(Modifier.size(144.dp).background(colors.locationPinContainer.copy(alpha = 0.55f), CircleShape))
        Pin(Modifier.offset(26.dp, (-18).dp))
        Icon(
            painter = painterResource(Res.drawable.ic_nav_profile_filled),
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.offset((-34).dp, 30.dp).size(22.dp),
        )
        Text(
            text = stringResource(Res.string.onboarding_location_min_distance),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = colors.inverseOnSurface,
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (-6).dp)
                    .background(colors.inverseSurface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun Pin(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(Res.drawable.ic_post_location),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.locationPin,
        modifier = modifier.size(44.dp),
    )
}

/** Frame 12: a short sample chat, in the bubble style of the chat screen (frame 5). */
@Composable
internal fun ChatArt() {
    Column(modifier = Modifier.width(248.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SampleBubble(Res.string.onboarding_chat_sample_1, own = false)
        SampleBubble(Res.string.onboarding_chat_sample_2, own = true)
        SampleBubble(Res.string.onboarding_chat_sample_3, own = false)
    }
}

@Composable
private fun ColumnScope.SampleBubble(
    text: StringResource,
    own: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (own) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (own) colors.onPrimaryContainer else colors.onSurface,
        shape = RoundedCornerShape(18.dp, 18.dp, if (own) 6.dp else 18.dp, if (own) 18.dp else 6.dp),
        modifier = Modifier.align(if (own) Alignment.End else Alignment.Start).widthIn(max = 213.dp),
    ) {
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}
