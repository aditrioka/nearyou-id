package id.nearyou.app.screens.guest

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.screens.home.ComposerFab
import id.nearyou.app.screens.home.HomeFeedTabRow
import id.nearyou.app.screens.home.Tab
import id.nearyou.app.screens.shell.HomeBrandTopBar
import id.nearyou.app.screens.shell.Section
import id.nearyou.app.screens.shell.SectionBar
import id.nearyou.app.screens.shell.SideBar
import id.nearyou.app.screens.shell.shellWindowInsets
import id.nearyou.app.ui.components.BarHeight
import id.nearyou.app.ui.components.LocalHidingBars
import id.nearyou.app.ui.components.LocalTabletWindow
import id.nearyou.app.ui.components.PageColumn
import id.nearyou.app.ui.components.SideBarWidth
import id.nearyou.app.ui.components.hidesUpwards
import id.nearyou.app.ui.components.rememberHidingBars
import org.koin.compose.koinInject

/**
 * The first screen without a session (`mobile-guest-browse`, mockup frames 21 and 22): the home chrome around
 * a read-only Global feed. Every action that needs an account opens [LoginWallSheet] and does nothing else.
 *
 * Separate from `AppShellScreen` because that shell registers the push token, reads the unread badges and
 * loads ads, none of which may run for a guest. [onLogin] pushes the sign-in screen on top, so going back
 * returns to the loaded feed.
 */
@Composable
fun GuestHomeScreen(onLogin: () -> Unit) {
    val flow = koinInject<GuestFeedFlow>()
    val viewModel = viewModel { GuestFeedViewModel(flow) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    var wallAction by rememberSaveable { mutableStateOf<GuestWallAction?>(null) }
    val bars = rememberHidingBars()
    val logoBarHeight = with(LocalDensity.current) { BarHeight.toPx() }

    val tablet = LocalTabletWindow.current
    val openSection = { section: Section ->
        when (section) {
            Section.Home -> bars.show()
            Section.Cari -> wallAction = GuestWallAction.Search
            Section.Notifikasi -> wallAction = GuestWallAction.Notifications
            Section.Pesan -> wallAction = GuestWallAction.Chat
            Section.Profil -> wallAction = GuestWallAction.OwnProfile
        }
    }
    val writePost = { wallAction = GuestWallAction.CreatePost }

    Box {
        PageColumn(sideBarWidth = SideBarWidth) {
            Scaffold(
                topBar = { if (!tablet) HomeBrandTopBar(bars) },
                bottomBar = { if (!tablet) SectionBar(selected = Section.Home, onSelect = openSection, bars = bars) },
                contentWindowInsets = shellWindowInsets,
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        HomeFeedTabRow(
                            selected = Tab.Global,
                            onSelect = { tab ->
                                when (tab) {
                                    Tab.Nearby -> wallAction = GuestWallAction.NearbyFeed
                                    Tab.Following -> wallAction = GuestWallAction.FollowingFeed
                                    Tab.Global -> Unit
                                }
                            },
                            modifier = Modifier.hidesUpwards { bars.hidden - logoBarHeight },
                        )
                        CompositionLocalProvider(LocalHidingBars provides bars.takeUnless { tablet }) {
                            GuestFeed(
                                uiState = uiState,
                                isRefreshing = isRefreshing,
                                onReload = viewModel::reload,
                                onGatedAction = { wallAction = it },
                                onLogin = onLogin,
                            )
                        }
                    }
                    if (!tablet) {
                        ComposerFab(
                            onClick = writePost,
                            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
                        )
                    }
                }
            }
        }
        if (tablet) SideBar(selected = Section.Home, onSelect = openSection, onWrite = writePost)
    }

    wallAction?.let { action ->
        LoginWallSheet(
            action = action,
            onLogin = {
                wallAction = null
                onLogin()
            },
            onDismiss = { wallAction = null },
        )
    }
}
