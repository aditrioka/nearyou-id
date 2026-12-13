rootProject.name = "build-logic"

// Google's Maven Central mirror first, as in the root settings.gradle.kts (#674). Without this block
// the `kotlin-dsl` plugin's dependencies (kotlin-stdlib, kotlin-gradle-plugin) resolve through the
// portal, which redirects them to repo.maven.apache.org: the source of the HTTP 429 build failures.
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        // Same group filter as the root settings: only Google's own coordinates are looked up on
        // Google Maven, so every other build-logic dependency skips that probe.
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        // Ktor + ktlint plugin jars live only on the portal; it also redirects Central artifacts the
        // mirror lacks, so no separate mavenCentral() probe is needed.
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
