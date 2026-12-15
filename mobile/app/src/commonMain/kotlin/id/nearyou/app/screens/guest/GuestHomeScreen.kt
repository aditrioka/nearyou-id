package id.nearyou.app.screens.guest

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.data.guest.GuestFeedFlow
import id.nearyou.app.screens.home.ComposerFab
import id.nearyou.app.screens.home.HomeFeedTabRow
import id.nearyou.app.screens.home.Tab
import id.nearyou.app.screens.shell.HomeBrandTopBar
import id.nearyou.app.screens.shell.Section
import id.nearyou.app.screens.shell.SectionBar
import org.koin.compose.koinInject

/**
 * The first screen without a session (`mobile-guest-browse`, mockup frames 21 and 22): the home chrome around
 * a read-only Global feed. Every action that needs an account opens [LoginWallSheet] and does nothing else.
 *
 * Separate from `AppShellScreen` because that shell registers the push token, polls the unread badge and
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

    Scaffold(
        topBar = {
            HomeBrandTopBar(
                onOpenChat = { wallAction = GuestWallAction.Chat },
                onOpenSearch = { wallAction = GuestWallAction.Search },
            )
        },
        bottomBar = {
            SectionBar(
                selected = Section.Home,
                onSelect = { section ->
                    when (section) {
                        Section.Home -> Unit
                        Section.Notifikasi -> wallAction = GuestWallAction.Notifications
                        Section.Profil -> wallAction = GuestWallAction.OwnProfile
                    }
                },
            )
        },
        floatingActionButton = { ComposerFab(onClick = { wallAction = GuestWallAction.CreatePost }) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            HomeFeedTabRow(
                selected = Tab.Global,
                onSelect = { tab ->
                    when (tab) {
                        Tab.Nearby -> wallAction = GuestWallAction.NearbyFeed
                        Tab.Following -> wallAction = GuestWallAction.FollowingFeed
                        Tab.Global -> Unit
                    }
                },
            )
            GuestFeed(
                uiState = uiState,
                isRefreshing = isRefreshing,
                onReload = viewModel::reload,
                onGatedAction = { wallAction = it },
                onLogin = onLogin,
            )
        }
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
