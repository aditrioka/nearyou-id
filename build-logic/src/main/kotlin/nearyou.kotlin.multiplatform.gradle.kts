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
