package id.nearyou.app.screens.timeline

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import id.nearyou.app.ui.components.NearYouBottomSheet
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_activate_premium
import id.nearyou.resources.generated.resources.radius_endpoint_farthest
import id.nearyou.resources.generated.resources.radius_endpoint_nearest
import id.nearyou.resources.generated.resources.radius_sheet_title
import id.nearyou.resources.generated.resources.radius_upsell_body
import id.nearyou.resources.generated.resources.radius_value_km
import id.nearyou.resources.theme.topBarTitle
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Test tag on the radius slider (mobile-nearby-radius-slider) — lets the screen test drag/assert it. */
const val NEARBY_RADIUS_SLIDER_TAG: String = "nearbyRadiusSlider"

/**
 * The radius sheet of the Sekitar tab (`mobile-nearby-radius-slider`): a [Slider] over [NEARBY_RADIUS_POSITIONS_M], the
 * value under the thumb beside the title, and the four positions as labels. On release [onSelect] gets the position.
 *
 * The ViewModel rejects a Free viewer's selection (the radius stays 20 km and [radiusUpsell] fires), so the thumb goes
 * back: a rejected attempt does not change [selectedRadiusM], which makes [radiusUpsell] the second re-sync trigger.
 * [offerPremium] adds what Premium changes, for a viewer known to be Free.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NearbyRadiusSheet(
    selectedRadiusM: Int,
    radiusUpsell: Boolean,
    offerPremium: Boolean,
    onSelect: (Int) -> Unit,
    onActivatePremium: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val positions = NEARBY_RADIUS_POSITIONS_M
    val selectedIndex = positions.indexOf(selectedRadiusM).coerceAtLeast(0)
    var thumb by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    LaunchedEffect(selectedRadiusM, radiusUpsell) { thumb = selectedIndex.toFloat() }

    fun thumbIndex() = thumb.roundToInt().coerceIn(0, positions.lastIndex)
    val title = stringResource(Res.string.radius_sheet_title)
    val value = stringResource(Res.string.radius_value_km, positions[thumbIndex()] / 1000)

    NearYouBottomSheet(onDismiss = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            Row {
                Text(
                    text = title,
                    style = MaterialTheme.typography.topBarTitle,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Text(text = value, style = MaterialTheme.typography.topBarTitle, color = MaterialTheme.colorScheme.primary)
            }
            RadiusSlider(
                position = thumb,
                onPositionChange = { thumb = it },
                onRelease = { onSelect(positions[thumbIndex()]) },
                modifier =
                    Modifier.fillMaxWidth().padding(top = 12.dp).testTag(NEARBY_RADIUS_SLIDER_TAG).semantics {
                        contentDescription = title
                        stateDescription = value
                    },
            )
            RadiusLabels(shownIndex = thumbIndex())
            if (offerPremium) {
                Text(
                    text = stringResource(Res.string.radius_upsell_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Button(
                    onClick = { scope.launch { sheetState.hide() }.invokeOnCompletion { onActivatePremium() } },
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(Res.string.cta_activate_premium))
                }
            }
        }
    }
}

/** Material's slider with a thin track and a round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RadiusSlider(
    position: Float,
    onPositionChange: (Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier,
) {
    val last = NEARBY_RADIUS_POSITIONS_M.lastIndex
    val interactions = remember { MutableInteractionSource() }
    Slider(
        value = position,
        onValueChange = onPositionChange,
        onValueChangeFinished = onRelease,
        valueRange = 0f..last.toFloat(),
        steps = last - 1,
        interactionSource = interactions,
        thumb = { SliderDefaults.Thumb(interactionSource = interactions, thumbSize = DpSize(22.dp, 22.dp)) },
        track = { SliderDefaults.Track(sliderState = it, modifier = Modifier.height(8.dp), thumbTrackGapSize = 0.dp) },
        modifier = modifier,
    )
}

/** The four positions, each below its place on the track. */
@Composable
private fun RadiusLabels(shownIndex: Int) {
    val last = NEARBY_RADIUS_POSITIONS_M.lastIndex
    Box(modifier = Modifier.fillMaxWidth()) {
        NEARBY_RADIUS_POSITIONS_M.forEachIndexed { index, radiusM ->
            val (side, endpoint) =
                when (index) {
                    0 -> Alignment.Start to Res.string.radius_endpoint_nearest
                    last -> Alignment.End to Res.string.radius_endpoint_farthest
                    else -> Alignment.CenterHorizontally to null
                }
            Column(modifier = Modifier.align(BiasAlignment(-1f + 2f * index / last, -1f)), horizontalAlignment = side) {
                Text(
                    text = stringResource(Res.string.radius_value_km, radiusM / 1000),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold.takeIf { index == shownIndex },
                )
                if (endpoint != null) {
                    Text(
                        text = stringResource(endpoint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
