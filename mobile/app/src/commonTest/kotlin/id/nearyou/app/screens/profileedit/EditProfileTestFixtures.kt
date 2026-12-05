package id.nearyou.app.screens.profileedit

import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.profile.UserProfile

/** The frame-8 prefill: "Raka Pratama" / "Penyuka kopi" (both 12 code points). Shared by the VM, screen and
 *  iOS-flow tests (commonTest is visible to androidUnitTest + iosTest). */
fun editProfileSelf(
    displayName: String = "Raka Pratama",
    bio: String? = "Penyuka kopi",
): ProfileOutcome =
    ProfileOutcome.Loaded(
        UserProfile(
            userId = "self-id",
            username = "raka.jkt",
            displayName = displayName,
            bio = bio,
            followerCount = 0,
            followingCount = 0,
            isSelf = true,
            followedByViewer = false,
            isPremium = false,
            isPrivate = false,
        ),
    )
