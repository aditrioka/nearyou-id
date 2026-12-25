package id.nearyou.app.screens.shell

import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.chat.FakeConversationsFlow
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.block.FakeBlockSubmitter
import id.nearyou.app.data.like.FakeLikeFlow
import id.nearyou.app.data.like.LikeFlow
import id.nearyou.app.data.post.FakePostDeleteBackend
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.FakeProfilePostsFlow
import id.nearyou.app.data.profile.ProfilePostsFlow
import id.nearyou.app.data.report.FakeReportSubmitter
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.location.FakeLocationPermissionController
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.location.LocationPermissionStatus
import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.push.fakeFcmTokenRegistrar
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import id.nearyou.app.timeline.FakeFollowingTimelineFlow
import id.nearyou.app.timeline.FakeGlobalTimelineFlow
import id.nearyou.app.timeline.FakeNearbyTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineFlow
import id.nearyou.app.timeline.FollowingTimelineOutcome
import id.nearyou.app.timeline.GlobalTimelineFlow
import id.nearyou.app.timeline.GlobalTimelineOutcome
import id.nearyou.app.timeline.NearbyTimelineFlow
import id.nearyou.app.timeline.NearbyTimelineOutcome
import id.nearyou.app.timeline.fakeFollowingPost
import id.nearyou.app.timeline.fakeGlobalPost
import id.nearyou.app.timeline.fakeNearbyPost
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * One fake per collaborator a composed [AppShellScreen] injects (chat-bottom-nav-section task 3.9), shared by the shell
 * tests and the hosts that reach the Pesan list under `HomeRoute`. A test keeps the fakes it asserts on and loads its
 * own module after [module] to add or override bindings (Koin `allowOverride`).
 */
internal class ShellTestFakes(
    val nearby: FakeNearbyTimelineFlow =
        FakeNearbyTimelineFlow(NearbyTimelineOutcome.Loaded(listOf(fakeNearbyPost(content = "NEARBY_POST")), null, null)),
    val following: FakeFollowingTimelineFlow =
        FakeFollowingTimelineFlow(FollowingTimelineOutcome.Loaded(listOf(fakeFollowingPost(content = "FOLLOWING_POST")), null, null)),
    val global: FakeGlobalTimelineFlow =
        FakeGlobalTimelineFlow(GlobalTimelineOutcome.Loaded(listOf(fakeGlobalPost(content = "GLOBAL_POST")), null, null)),
    val notifications: FakeNotificationsFlow =
        FakeNotificationsFlow(
            outcome = NotificationsOutcome.Loaded(listOf(fakeNotification(type = "post_liked")), null),
            unreadCountValue = 0L,
        ),
    val conversations: FakeConversationsFlow = FakeConversationsFlow(),
) {
    val module: Module =
        module {
            single<NearbyTimelineFlow> { nearby }
            single<FollowingTimelineFlow> { following }
            single<GlobalTimelineFlow> { global }
            single<LikeFlow> { FakeLikeFlow() }
            single<ReportSubmitter> { FakeReportSubmitter() }
            single<BlockSubmitter> { FakeBlockSubmitter() }
            single<PostDeleteRepository> { FakePostDeleteBackend().repository }
            single { PostChanges() }
            single<NotificationsFlow> { notifications }
            // The Pesan section's list and the shell's Pesan badge.
            single<ConversationsFlow> { conversations }
            // The Profil section renders the live self profile (isSelf = true → no follow/block/report actions).
            single<ProfileFlow> {
                FakeProfileFlow(profileOutcome = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(isSelf = true)))
            }
            single<SelfUserIdProvider> { FakeSelfUserIdProvider("self-1") }
            single<ProfilePostsFlow> { FakeProfilePostsFlow() }
            single { fakeFcmTokenRegistrar() }
            single<LocationPermissionController> { FakeLocationPermissionController(current = LocationPermissionStatus.GRANTED) }
        }
}
