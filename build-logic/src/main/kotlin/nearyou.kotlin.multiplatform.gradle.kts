import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.native.tasks.PodGenTask

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jlleitschuh.gradle.ktlint")
}

ktlint {
    android.set(false)
    ignoreFailures.set(false)
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}

tasks.named("check") {
    dependsOn("ktlintCheck")
}

// Xcode 27 rejects iOS deployment targets below 15.0, but many pods still declare 12.0 or 13.0 and
// Kotlin only raises them to 12.0 in the pod project it generates. Dropping each pod's own value makes
// it inherit the module's `ios.deploymentTarget`. `iosApp/Podfile` does the same for the Xcode build.
// Kotlin 2.4.20 raises the floor to 15.0 itself: delete this block when `kotlin` reaches it.
tasks.withType<PodGenTask>().configureEach {
    doLast {
        val podfile = (this as PodGenTask).podfile.get()
        val perConfig = "target.build_configurations.each do |config|\n"
        val generated = podfile.readText()
        check(perConfig in generated) { "Kotlin changed its generated Podfile; review the Xcode 27 deployment-target fix" }
        podfile.writeText(
            generated.replace(perConfig, "$perConfig      config.build_settings.delete('IPHONEOS_DEPLOYMENT_TARGET')\n"),
        )
    }
}

// Android keeps the Compose versions it had while iOS moves on: AndroidX Compose 1.12+ needs AGP 9.1 and
// compileSdk 37, and iOS needs 1.12.1+ (CMP-10615, the app dies while VoiceOver reads the screen). On an Android
// classpath, a request for a newer minor than the `androidHold-*` entry in libs.versions.toml gets that entry; older
// requests stay as they are. Delete the block and the entries with the AGP 9 upgrade (docs/11 § 1).
val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun held(alias: String) = catalog.findVersion("androidHold-$alias").get().requiredVersion

fun minorOf(version: String?): KotlinVersion {
    val parts = version.orEmpty().split('.').mapNotNull { it.toIntOrNull() }
    return KotlinVersion(parts.getOrElse(0) { 0 }, parts.getOrElse(1) { 0 })
}

// The first match wins, so material3 comes before the group it sits under.
val androidHold =
    mapOf(
        "org.jetbrains.compose.material3" to held("material3"),
        "org.jetbrains.compose" to held("compose"),
        "org.jetbrains.androidx.lifecycle" to held("lifecycle"),
    )
configurations.configureEach {
    val platform = attributes
    resolutionStrategy.eachDependency {
        if (platform.getAttribute(KotlinPlatformType.attribute) == KotlinPlatformType.androidJvm) {
            val held = androidHold.entries.firstOrNull { requested.group.startsWith(it.key) }?.value
            if (held != null && minorOf(requested.version) > minorOf(held)) useVersion(held)
        }
    }
}
