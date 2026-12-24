package id.nearyou.app.ui.components

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** `mobile-design-system` § "The posts loading text is shown only where posts load". */
class LoadingCopySourceGuardTest {
    @Test
    fun postsLoadingText_isUsedOnlyWherePostsLoad() {
        val root =
            generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").exists() }
        val users =
            File(root, "mobile/app/src/commonMain").walk()
                .filter { it.extension == "kt" && "Res.string.timeline_loading" in it.readText() }
                .map { it.name }
                .toSet()
        assertEquals(
            setOf(
                "FollowingTimelineScreen.kt",
                "GlobalTimelineScreen.kt",
                "GuestFeed.kt",
                "NearbyTimelineScreen.kt",
                "ProfilePostsSection.kt",
                "SearchStates.kt",
            ),
            users,
            "a surface that loads no posts says Res.string.loading",
        )
    }
}
