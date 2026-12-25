plugins {
    id("nearyou.ktor")
}

group = "id.nearyou.app"
version = "1.0.0"

application {
    // Delegates to EngineMain; `migrate` runs Flyway and exits instead (the pre-deploy job, #657).
    mainClass.set("id.nearyou.app.ApplicationKt")

    val isDevelopment: Boolean = project.ext.has("development")
    applicationDefaultJvmArgs = listOf("-Dio.ktor.development=$isDevelopment")
}

dependencies {
    implementation(projects.shared.tmp)
    implementation(projects.shared.distance)
    implementation(projects.core.domain)
    implementation(projects.core.data)
    implementation(projects.infra.cloudVision)
    implementation(projects.infra.cloudflareImages)
    implementation(projects.infra.fcm)
    implementation(projects.infra.oidc)
    implementation(projects.infra.openaiModeration)
    implementation(projects.infra.otel)
    implementation(projects.infra.r2)
    implementation(projects.infra.redis)
    implementation(projects.infra.remoteConfig)
    implementation(projects.infra.resend)
    implementation(projects.infra.revenuecatApi)
    implementation(projects.infra.sentryJvm)
    implementation(projects.infra.supabase)

    implementation(libs.logback)
    implementation(libs.ktor.serverCore)
    implementation(libs.ktor.serverNetty)
    implementation(platform(libs.netty.bom))
    implementation(libs.ktor.serverContentNegotiation)
    implementation(libs.ktor.serverStatusPages)
    implementation(libs.ktor.serverCallLogging)
    implementation(libs.ktor.serverCallId)
    implementation(libs.ktor.serverCompression)
    implementation(libs.ktor.serverBodyLimit)
    implementation(libs.ktor.serverAuth)
    implementation(libs.ktor.serverAuthJwt)
    implementation(libs.ktor.serverSessions)
    implementation(libs.ktor.serializationKotlinxJson)
    implementation(libs.ktor.serverPebble)

    // Admin auth (Admin #3 `admin-login-argon2-totp`): Argon2id password
    // verification via Password4j + TOTP RFC 6238 verification via samstevens
    // java-totp. AES-256-GCM for `admin_users.totp_secret_encrypted`
    // decryption uses JCA built-ins (no third-party).
    implementation(libs.password4j)
    implementation(libs.samstevens.totp)
    // Admin passkeys (`admin-account-security-passkeys`): WebAuthn verification.
    implementation(libs.webauthn4j.core)
    implementation(libs.ktor.clientCore)
    implementation(libs.ktor.clientCio)
    implementation(libs.ktor.clientContentNegotiation)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)

    implementation(libs.koin.core)
    implementation(libs.koin.ktor)
    implementation(libs.koin.loggerSlf4j)

    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.databasePostgresql)
    implementation(libs.hikaricp)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.ktor.serverTestHost)
    testImplementation(libs.ktor.clientMock)
    testImplementation(libs.ktor.clientApache5)
    testImplementation(libs.kotest.runnerJunit5)
    testImplementation(libs.kotest.assertionsCore)
    // The V10 notifications smoke test constructs `PGobject` directly to seed
    // jsonb columns; promote the driver out of runtime-only on the test classpath.
    testImplementation(libs.postgresql)

    // Tests that exercise FcmDispatcher end-to-end (e.g., shutdown-WARN test)
    // need the Firebase Admin SDK types because `FcmSender` references
    // `com.google.firebase.messaging.Message`. The `:infra:fcm` module
    // declares the SDK as `implementation` (not `api`) per design D16; the
    // test classpath promotes it locally for tests only.
    testImplementation(libs.firebase.admin)

    // SpanRecorder + FailingSpanProcessor test fixtures from `:infra:otel`,
    // consumed by `chat-realtime-broadcast` + `fcm-push-dispatch` pairing tests.
    testImplementation(testFixtures(projects.infra.otel))
    // SentryEventRecorder (vendor-free) from `:infra:sentry-jvm` — SentryErrorCaptureTest.
    testImplementation(testFixtures(projects.infra.sentryJvm))

    // RecordingModerationClient test fixture from `:infra:openai-moderation`, consumed by
    // Layer3Moderator + integration tests for the `text-moderation-perspective-api-layer`
    // capability (vendor pivoted from Perspective → OpenAI mid-implementation; the
    // capability name retains the historical "perspective" branding per the
    // proposal.md vendor-swap amendment).
    testImplementation(testFixtures(projects.infra.openaiModeration))

    detektPlugins(projects.lint.detektRules)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // BackupReconcileParityTest runs this file, so a change to it must re-run the tests.
    inputs.file(rootProject.file("dev/backup/reconcile.sql")).withPathSensitivity(PathSensitivity.RELATIVE)
    // Same for the scripts and workflows that MainDataSourceConfigTest reads and runs.
    inputs.files(rootProject.file("dev/scripts"), rootProject.file(".github/workflows"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Forward Kotest system properties (e.g. -Dkotest.tags=!network) to the test JVM.
    listOf("kotest.tags", "kotest.filter.tests", "kotest.filter.specs").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
}

// Dev-only: mint an access JWT for an existing users.id, for manual curl smoke tests.
// Wrapped by `dev/scripts/mint-dev-jwt.sh`. Reads KTOR_RSA_PRIVATE_KEY from the env.
tasks.register<JavaExec>("mintDevJwt") {
    group = "application"
    description = "Mint a dev access JWT for the given user UUID."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("id.nearyou.app.dev.MintDevJwtKt")
    standardInput = System.`in`
    // Quiet down Gradle's own output so the captured stdout is just the token.
    logging.captureStandardOutput(LogLevel.QUIET)
}

// Operator-only: generate the SQL INSERT for a new admin_users row (Argon2id
// password hash + AES-GCM-encrypted TOTP secret). Wrapped by
// dev/scripts/admin-bootstrap/admin-bootstrap.sh. Reads the AES key from
// ADMIN_TOTP_AES_KEY_BASE64. Never run in prod without the prod key slot.
tasks.register<JavaExec>("adminBootstrap") {
    group = "application"
    description = "Generate the SQL INSERT for a new admin (admin-login-argon2-totp bootstrap)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("id.nearyou.app.dev.AdminBootstrapMainKt")
    standardInput = System.`in`
    logging.captureStandardOutput(LogLevel.QUIET)
}
