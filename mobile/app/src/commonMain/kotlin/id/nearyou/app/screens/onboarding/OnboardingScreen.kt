package id.nearyou.app.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.account_loss_disclosure
import id.nearyou.resources.generated.resources.account_separation_disclosure
import id.nearyou.resources.generated.resources.chat_moderation_disclosure
import id.nearyou.resources.generated.resources.cta_continue
import id.nearyou.resources.generated.resources.ic_alternate_email
import id.nearyou.resources.generated.resources.ic_chat_bubble
import id.nearyou.resources.generated.resources.ic_lock
import id.nearyou.resources.generated.resources.ic_nav_profile
import id.nearyou.resources.generated.resources.onboarding_chat_body
import id.nearyou.resources.generated.resources.onboarding_chat_title
import id.nearyou.resources.generated.resources.onboarding_cta_start
import id.nearyou.resources.generated.resources.onboarding_disclosures_title
import id.nearyou.resources.generated.resources.onboarding_location_body
import id.nearyou.resources.generated.resources.onboarding_location_title
import id.nearyou.resources.generated.resources.onboarding_nearby_body
import id.nearyou.resources.generated.resources.onboarding_nearby_title
import id.nearyou.resources.generated.resources.onboarding_skip
import id.nearyou.resources.generated.resources.onboarding_slide_position
import id.nearyou.resources.generated.resources.onboarding_username_body
import id.nearyou.resources.generated.resources.onboarding_username_title
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** The slides after the username page, in order (mockup frames 10–12). */
private enum class Slide(val title: StringResource, val body: StringResource, val art: @Composable () -> Unit) {
    NEARBY(Res.string.onboarding_nearby_title, Res.string.onboarding_nearby_body, { NearbyArt() }),
    LOCATION(Res.string.onboarding_location_title, Res.string.onboarding_location_body, { LocationArt() }),
    CHAT(Res.string.onboarding_chat_title, Res.string.onboarding_chat_body, { ChatArt() }),
}

private val PAGE_PADDING = 16.dp

/**
 * Shown once after a sign-up (`mobile-onboarding`, mockup frames 23 and 10–12): page 0 is the username page with the
 * account disclosures, pages 1–3 are the intro slides. [username] is empty when the sign-up response had none.
 *
 * The top row, the dots and the button sit outside the pager and follow the lower of the current and the settled page,
 * so on the way forward they advance once the next page has settled. The button ignores taps until then, and for at
 * least the length of a double tap (pages change at once with animations off), so a double tap can neither skip a page
 * nor finish onboarding by accident.
 */
@Composable
fun OnboardingScreen(
    username: String,
    onFinish: () -> Unit,
) {
    val pagerState = rememberPagerState { 1 + Slide.entries.size }
    val scope = rememberCoroutineScope()
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var move by remember { mutableStateOf<Job?>(null) }
    val page = minOf(pagerState.currentPage, pagerState.settledPage)
    val slide = Slide.entries.getOrNull(page - 1)
    val isLast = page == pagerState.pageCount - 1
    val goTo = { target: Int ->
        move =
            scope.launch {
                launch { delay(doubleTapMillis) }
                pagerState.animateScrollToPage(target)
            }
    }
    // A restore in the middle of a page change keeps the offset between the two pages.
    LaunchedEffect(Unit) { pagerState.scrollToPage(pagerState.currentPage) }

    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = page > 0,
        onBackCompleted = { goTo(page - 1) },
    )

    val title =
        when {
            slide != null -> stringResource(slide.title)
            username.isNotEmpty() -> stringResource(Res.string.onboarding_username_title, username)
            else -> stringResource(Res.string.onboarding_disclosures_title)
        }
    var announcedPage by remember { mutableIntStateOf(page) }
    LaunchedEffect(page) {
        if (page != announcedPage) {
            announcedPage = page
            announcePage(title)
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding()
                .semantics { paneTitle = title },
    ) {
        // "Lewati" always takes its height, so a page does not move when it appears. Hidden, it is neither drawn nor read.
        val canSkip = slide != null && !isLast
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            TextButton(
                onClick = onFinish,
                enabled = canSkip,
                modifier = Modifier.align(Alignment.CenterEnd).then(if (canSkip) Modifier else Modifier.alpha(0f).clearAndSetSemantics { }),
            ) {
                Text(text = stringResource(Res.string.onboarding_skip))
            }
        }
        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth()) { index ->
            val pageSlide = Slide.entries.getOrNull(index - 1)
            BoxWithConstraints {
                val height = maxHeight - PAGE_PADDING * 2
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = if (pageSlide == null) 24.dp else 28.dp, vertical = PAGE_PADDING),
                    horizontalAlignment = if (pageSlide == null) Alignment.Start else Alignment.CenterHorizontally,
                    verticalArrangement = if (pageSlide == null) Arrangement.Top else Arrangement.Center,
                ) {
                    if (pageSlide == null) UsernamePage(username) else SlidePage(pageSlide, height)
                }
            }
        }
        // Always takes its height, so the button does not move between the username page and the slides.
        Box(modifier = Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.Center) {
            if (slide != null) PageDots(current = page - 1)
        }
        Button(
            onClick = {
                when {
                    move?.isActive == true -> Unit
                    isLast -> onFinish()
                    else -> goTo(page + 1)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp).heightIn(min = 48.dp),
        ) {
            Text(text = stringResource(if (isLast) Res.string.onboarding_cta_start else Res.string.cta_continue))
        }
    }
}

@Composable
private fun ColumnScope.UsernamePage(username: String) {
    if (username.isNotEmpty()) {
        Icon(
            painter = painterResource(Res.drawable.ic_alternate_email),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = stringResource(Res.string.onboarding_username_title, username),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 16.dp).semantics { heading() },
        )
        Text(
            text = stringResource(Res.string.onboarding_username_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 32.dp),
        )
    }
    Text(
        text = stringResource(Res.string.onboarding_disclosures_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() },
    )
    Disclosure(Res.drawable.ic_lock, Res.string.account_loss_disclosure)
    Disclosure(Res.drawable.ic_nav_profile, Res.string.account_separation_disclosure)
    Disclosure(Res.drawable.ic_chat_bubble, Res.string.chat_moderation_disclosure)
}

@Composable
private fun Disclosure(
    icon: DrawableResource,
    text: StringResource,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
    }
}

/** [slide]'s picture above its text, or only the text when [height] cannot hold both (landscape, large text). */
@Composable
private fun SlidePage(
    slide: Slide,
    height: Dp,
) {
    Layout(
        content = {
            Box(modifier = Modifier.clearAndSetSemantics { }) { slide.art() }
            SlideText(slide)
        },
    ) { measurables, constraints ->
        val (picture, words) = measurables.map { it.measure(constraints) }
        val fits = picture.height + words.height <= height.roundToPx()
        val top = if (fits) picture.height else 0
        layout(constraints.maxWidth, top + words.height) {
            if (fits) picture.place((constraints.maxWidth - picture.width) / 2, 0)
            words.place((constraints.maxWidth - words.width) / 2, top)
        }
    }
}

@Composable
private fun SlideText(slide: Slide) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(slide.title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 28.dp).semantics { heading() },
        )
        Text(
            text = stringResource(slide.body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp).widthIn(max = 480.dp),
        )
    }
}

@Composable
private fun PageDots(current: Int) {
    val description = stringResource(Res.string.onboarding_slide_position, current + 1, Slide.entries.size)
    Row(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Slide.entries.indices.forEach { index ->
            val selected = index == current
            Box(
                modifier =
                    Modifier
                        .size(width = if (selected) 20.dp else 6.dp, height = 6.dp)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        ),
            )
        }
    }
}
