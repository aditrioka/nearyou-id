package id.nearyou.app.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import id.nearyou.app.ui.components.NearYouTopBar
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
import id.nearyou.resources.theme.rowText
import id.nearyou.resources.theme.stateTitle
import id.nearyou.resources.theme.topBarTitle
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

/** Free space above and below a slide's picture. */
private val ART_GAP = 8.dp

/** With less room than this above the text no slide draws its picture (half the height of the largest one). */
private val MIN_ART_ROOM = 140.dp

/**
 * Shown once after a sign-up (`mobile-onboarding`, mockup frames 23 and 10–12): page 0 is the username page with the
 * account disclosures, pages 1–3 are the intro slides. [username] is empty when the sign-up response had none.
 *
 * The bar, the dots and the button sit outside the pager and follow the lower of the current and the settled page,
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

    Scaffold(
        modifier = Modifier.semantics { paneTitle = title },
        topBar = {
            NearYouTopBar(
                title = {},
                actions = {
                    if (slide != null && !isLast) {
                        TextButton(onClick = onFinish) {
                            Text(text = stringResource(Res.string.onboarding_skip), fontWeight = FontWeight.Bold)
                        }
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth()) { index ->
                val pageSlide = Slide.entries.getOrNull(index - 1)
                val scroll = rememberScrollState()
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val height = maxHeight
                    Column(modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp)) {
                        if (pageSlide == null) UsernamePage(username) else SlidePage(pageSlide, height)
                    }
                    if (scroll.canScrollForward || scroll.canScrollBackward) {
                        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = MaterialTheme.colorScheme.surfaceContainerHighest)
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
                modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(if (isLast) Res.string.onboarding_cta_start else Res.string.cta_continue),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun UsernamePage(username: String) {
    Column(modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)) {
        if (username.isNotEmpty()) {
            Icon(
                painter = painterResource(Res.drawable.ic_alternate_email),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = stringResource(Res.string.onboarding_username_title, username),
                style = MaterialTheme.typography.stateTitle,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 12.dp).semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.onboarding_username_body),
                style = MaterialTheme.typography.rowText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
            )
        }
        Text(
            text = stringResource(Res.string.onboarding_disclosures_title),
            style = MaterialTheme.typography.topBarTitle,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Disclosure(Res.drawable.ic_lock, Res.string.account_loss_disclosure)
        Disclosure(Res.drawable.ic_nav_profile, Res.string.account_separation_disclosure)
        Disclosure(Res.drawable.ic_chat_bubble, Res.string.chat_moderation_disclosure)
    }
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
            style = MaterialTheme.typography.rowText,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * [slide]'s text at the bottom of the [height] and its picture centered above. The text area is as high as the longest
 * text of the three slides, so the titles start at the same height. The picture shrinks to the room that is left, and
 * goes when that is too little (landscape, very large text).
 */
@Composable
private fun SlidePage(
    slide: Slide,
    height: Dp,
) {
    Layout(
        content = {
            Box(modifier = Modifier.clearAndSetSemantics { }) { slide.art() }
            SlideText(slide)
            // Only measured: never placed, never read.
            Slide.entries.forEach { if (it != slide) SlideText(it, Modifier.clearAndSetSemantics { }) }
        },
    ) { measurables, constraints ->
        val picture = measurables.first().measure(Constraints())
        val texts = measurables.drop(1).map { it.measure(constraints) }
        val text = texts.first()
        val top = (height.roundToPx() - texts.maxOf { it.height }).coerceAtLeast(0)
        val room = (top - 2 * ART_GAP.roundToPx()).toFloat()
        val scale = minOf(1f, room / picture.height, constraints.maxWidth.toFloat() / picture.width)
        layout(constraints.maxWidth, maxOf(height.roundToPx(), top + text.height)) {
            if (room >= MIN_ART_ROOM.toPx()) {
                picture.placeWithLayer((constraints.maxWidth - picture.width) / 2, (top - picture.height) / 2) {
                    scaleX = scale
                    scaleY = scale
                }
            }
            text.place(0, top)
        }
    }
}

@Composable
private fun SlideText(
    slide: Slide,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(slide.title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(slide.body),
            style = MaterialTheme.typography.rowText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp).widthIn(max = 480.dp),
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
