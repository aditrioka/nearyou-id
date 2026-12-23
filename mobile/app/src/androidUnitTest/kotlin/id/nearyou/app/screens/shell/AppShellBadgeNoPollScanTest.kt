package id.nearyou.app.screens.shell

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Strips block comments (incl. KDoc) then line comments, so the scanned files' own explanatory comments
 *  (which name the absent constructs — "never polled", "no timer") do not trip the scan
 *  (per `feedback_source_scan_guard_strip_comments`). */
private fun String.stripComments(): String {
    val noBlock = Regex("""/\*[\s\S]*?\*/""").replace(this, " ")
    return noBlock.lineSequence().joinToString("\n") { it.substringBefore("//") }
}

/**
 * Source-scan guards for the live Notifikasi unread badge (`mobile-notifications-live-unread-badge`, #197).
 *
 * 1. `mobile-home-tab-host` § "The badge is never polled": the badge is refreshed by push arrivals, resumes
 *    and section leaves — never by a polling loop / repeating delay / timer, in the VM or the shell. (The old
 *    one-shot guard's `.collect` needle is gone: the VM now legitimately collects the push-arrival signal.
 *    Its re-read behaviour is pinned by `AppShellViewModelTest`, not here.) The Pesan unread-conversation count
 *    (chat-bottom-nav-section) lives in the same two files and is held to the same rule.
 * 2. `mobile-push-message-handling` § "iOS push-driven badge refresh is deferred to the apple-paid lane":
 *    no iOS source (`iosMain` Kotlin, or the `iosApp` Swift host outside `Pods/`) records arrivals until #258
 *    wires the foreground-presentation hook — the change that
 *    does SHALL MODIFY that requirement and remove this negative guard.
 *
 * Needles are assembled from fragments AND the scanned source is comment-stripped, so neither the scanned
 * files' KDoc nor this guard's source trips it. Runs in every variant (NOT a Compose UI test).
 */
class AppShellBadgeNoPollScanTest {
    // Assembled (not contiguous literals): a polling loop, a repeating delay, and a timer — none may back
    // the unread badge.
    private val whileLoopNeedle = "while" + " ("
    private val delayNeedle = "delay" + "("
    private val timerNeedle = "Timer"
    private val arrivalSignalNeedle = "NotificationArrival" + "Signal"

    @Test
    fun appShellBadgeIsNeverPolled() {
        listOf("AppShellViewModel.kt", "AppShellScreen.kt").forEach { name ->
            val source =
                File(findRepoRoot(), "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/shell/$name")
                    .readText()
                    .stripComments()

            assertFalse(source.contains(whileLoopNeedle), "$name must not poll the unread badge in a loop")
            assertFalse(source.contains(delayNeedle), "$name must wire no repeating delay for the unread badge")
            assertFalse(source.contains(timerNeedle), "$name must wire no polling timer for the unread badge")
        }
        // Not vacuous for the Pesan count: its read lives in the scanned VM.
        val viewModel = File(findRepoRoot(), "mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/shell/AppShellViewModel.kt")
        assertTrue(viewModel.readText().stripComments().contains("unreadConversationCount("), "the scanned VM reads the Pesan count")
    }

    @Test
    fun iosRecordsNoPushArrivals_untilTheApplePaidLaneLands() {
        val root = findRepoRoot()
        val kotlin = File(root, "mobile/app/src/iosMain").walkTopDown().filter { it.isFile && it.extension == "kt" }
        // The Swift host could reach the exported signal through the framework; vendored Pods are not ours.
        val swift =
            File(root, "iosApp")
                .walkTopDown()
                .onEnter { it.name != "Pods" }
                .filter { it.isFile && it.extension == "swift" }
        val sources = (kotlin + swift).toList()
        assertTrue(sources.any { it.extension == "kt" }, "the iosMain source set must be found (else vacuous)")
        assertTrue(sources.any { it.name == "iOSApp.swift" }, "the iosApp Swift host must be found (else vacuous)")

        val offenders = sources.filter { it.readText().stripComments().contains(arrivalSignalNeedle) }
        assertTrue(
            offenders.isEmpty(),
            "iOS push-driven badge refresh is deferred to #258 — MODIFY the deferred requirement first: $offenders",
        )
    }

    private companion object {
        /** Walks up to the repo root (the dir holding settings.gradle.kts) so the scan resolves
         *  whether `user.dir` is the module dir or the repo root. */
        fun findRepoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir")).canonicalFile
            while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
                dir = dir.parentFile
            }
            return dir ?: error("could not locate the repo root (settings.gradle.kts) from ${System.getProperty("user.dir")}")
        }
    }
}
