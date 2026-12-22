package id.nearyou.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iosMain `supabaseConfig` reads `SupabaseUrl` / `SupabaseAnonKey` from Info.plist and falls back to an inert
 * placeholder, so a missing key never fails a build: chat silently runs REST-only on iOS. That happened from
 * `mobile-chat-screen` until `chat-read-receipts`. This scan keeps the keys and their per-environment values in place.
 */
class IosRealtimeConfigGuardTest {
    // The repo root is the first directory up from the test's working directory that holds settings.gradle.kts.
    private val root =
        generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
    private val ios = File(root, "iosApp")

    /** `NAME=value` assignments of an xcconfig, with `//` line comments dropped (`//` inside a value is a comment too). */
    private fun settings(name: String): Map<String, String> =
        File(ios, "Configuration/$name.xcconfig").readLines()
            .map { it.substringBefore("//").trim() }
            .filter { '=' in it && !it.startsWith("#") }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    @Test
    fun infoPlistReadsBothSupabaseKeysFromTheXcconfig() {
        // The key names come from the iosMain reader (url first, then the key), so a rename on one side fails here.
        val reader = File(root, "mobile/app/src/iosMain/kotlin/id/nearyou/app/config/SupabaseConfig.kt").readText()
        val keys =
            Regex("""objectForInfoDictionaryKey\("(\w+)"\)""")
                .findAll(reader)
                .map { it.groupValues[1] }
                .toList()
        assertEquals(2, keys.size, "the reader reads two Info.plist keys")
        val plist = File(ios, "iosApp/Info.plist").readText()
        assertTrue(Regex("""<key>${keys[0]}</key>\s*<string>\$\(SUPABASE_URL\)</string>""") in plist, keys[0])
        assertTrue(Regex("""<key>${keys[1]}</key>\s*<string>\$\(SUPABASE_ANON_KEY\)</string>""") in plist, keys[1])
    }

    @Test
    fun stagingMatchesTheAndroidStagingFlavor() {
        // The Android staging defaults in build.gradle.kts (the key split across literals): a rotation on one side only
        // fails here.
        val gradle = File(root, "mobile/app/build.gradle.kts").readText()
        val literal = Regex(""""([^"]*)"""")
        val url =
            literal
                .findAll(gradle.substringAfter("val stagingSupabaseUrl ="))
                .map { it.groupValues[1] }
                .first { it.startsWith("https://") }
        val keyLiterals = gradle.substringAfter("val stagingSupabaseAnonKey =").substringAfter("?: (").substringBefore(")")
        val key = literal.findAll(keyLiterals).joinToString("") { it.groupValues[1] }
        assertTrue(key.startsWith("eyJ"), "the Gradle staging key was found")
        val staging = settings("Staging")
        assertEquals(url, staging["SUPABASE_URL"]?.replace("\$(NY_SLASH)", "/"))
        assertEquals(key, staging["SUPABASE_ANON_KEY"])
    }

    @Test
    fun everyEnvironmentSetsAWholeUrlAndAKey() {
        for (env in listOf("Config", "Dev", "Staging", "Production")) {
            val s = settings(env)
            assertTrue(s["SUPABASE_URL"].orEmpty().matches(Regex("""https?:\$\(NY_SLASH\)\$\(NY_SLASH\)\S+""")), "$env SUPABASE_URL")
            assertTrue(s["SUPABASE_ANON_KEY"].orEmpty().isNotBlank(), "$env SUPABASE_ANON_KEY")
        }
    }

    @Test
    fun stagingIsTheBaseAndProductionNeverPointsAtStaging() {
        val staging = settings("Staging")
        assertEquals(staging["SUPABASE_URL"], settings("Config")["SUPABASE_URL"])
        assertEquals(staging["SUPABASE_ANON_KEY"], settings("Config")["SUPABASE_ANON_KEY"])
        val production = settings("Production")
        assertFalse(production["SUPABASE_URL"] == staging["SUPABASE_URL"])
        assertFalse(production["SUPABASE_ANON_KEY"] == staging["SUPABASE_ANON_KEY"])
    }
}
