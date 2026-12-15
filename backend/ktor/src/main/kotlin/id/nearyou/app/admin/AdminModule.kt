package id.nearyou.app.admin

import id.nearyou.app.account.DataExportProcessOutcome
import id.nearyou.app.account.DataExportSingleProcessor
import id.nearyou.app.admin.accountsecurity.AccountSecurityRepository
import id.nearyou.app.admin.accountsecurity.PasskeyCeremonies
import id.nearyou.app.admin.accountsecurity.RelyingParty
import id.nearyou.app.admin.accountsecurity.passkeyRequired
import id.nearyou.app.admin.actionslog.AdminActionsLogRepository
import id.nearyou.app.admin.adminaccounts.AdminAccountRepository
import id.nearyou.app.admin.appealreview.AppealReviewRepository
import id.nearyou.app.admin.auth.AdminAuditLogger
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminEnrollmentRoutes
import id.nearyou.app.admin.auth.AdminIpAllowlist
import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.AdminLogoutRoute
import id.nearyou.app.admin.auth.AdminUserRepository
import id.nearyou.app.admin.auth.SessionRepository
import id.nearyou.app.admin.auth.adminAuth
import id.nearyou.app.admin.auth.adminIpAllowlistGuard
import id.nearyou.app.admin.blockregistry.AdminBlockRegistryRepository
import id.nearyou.app.admin.chatredaction.ChatRedactionRepository
import id.nearyou.app.admin.dataexportqueue.DataExportQueueRepository
import id.nearyou.app.admin.deletionqueue.DeletionQueueRepository
import id.nearyou.app.admin.featureflags.FeatureFlagService
import id.nearyou.app.admin.featureflags.FeatureFlagToggleRateLimiter
import id.nearyou.app.admin.moderation.UserModerationRepository
import id.nearyou.app.admin.moderationqueue.ModerationQueueFlagRepository
import id.nearyou.app.admin.moderationqueue.ModerationQueueListRepository
import id.nearyou.app.admin.postedits.PostEditHistoryRepository
import id.nearyou.app.admin.postedits.PostEditHistoryService
import id.nearyou.app.admin.privacyflips.AdminPrivacyFlipsRepository
import id.nearyou.app.admin.ratelimit.AdminAccountActionRateLimiter
import id.nearyou.app.admin.ratelimit.CsamKominfoReportRateLimiter
import id.nearyou.app.admin.ratelimit.CsamMetadataDecryptRateLimiter
import id.nearyou.app.admin.ratelimit.DataExportTriggerRateLimiter
import id.nearyou.app.admin.ratelimit.DeletionQueueExpediteRateLimiter
import id.nearyou.app.admin.ratelimit.DestructiveActionRateLimiter
import id.nearyou.app.admin.ratelimit.GraceExpediteActionRateLimiter
import id.nearyou.app.admin.ratelimit.ModerationQueueFlagRateLimiter
import id.nearyou.app.admin.ratelimit.PrivacyFlipResolveRateLimiter
import id.nearyou.app.admin.ratelimit.ReferralGrantActionRateLimiter
import id.nearyou.app.admin.ratelimit.RejectedIdentifierClearRateLimiter
import id.nearyou.app.admin.ratelimit.ReservedUsernameActionRateLimiter
import id.nearyou.app.admin.ratelimit.UsernameOversightActionRateLimiter
import id.nearyou.app.admin.referralgrants.AdminReferralGrantRepository
import id.nearyou.app.admin.rejectedidentifiers.AdminRejectedIdentifiersRepository
import id.nearyou.app.admin.reportqueue.ReportQueueRepository
import id.nearyou.app.admin.reportqueue.ReportResolutionRepository
import id.nearyou.app.admin.reservedusernames.ReservedUsernamesRepository
import id.nearyou.app.admin.routes.AdminIndexStatsRepository
import id.nearyou.app.admin.routes.AdminLayout
import id.nearyou.app.admin.routes.accountSecurity
import id.nearyou.app.admin.routes.adminAccounts
import id.nearyou.app.admin.routes.adminActionsLog
import id.nearyou.app.admin.routes.adminAppealReview
import id.nearyou.app.admin.routes.adminBlockRegistry
import id.nearyou.app.admin.routes.adminChatRedaction
import id.nearyou.app.admin.routes.adminCsam
import id.nearyou.app.admin.routes.adminDataExportQueue
import id.nearyou.app.admin.routes.adminDeletionQueue
import id.nearyou.app.admin.routes.adminFeatureFlags
import id.nearyou.app.admin.routes.adminIndex
import id.nearyou.app.admin.routes.adminModerationQueue
import id.nearyou.app.admin.routes.adminModerationQueueFlag
import id.nearyou.app.admin.routes.adminPostEdits
import id.nearyou.app.admin.routes.adminPrivacyFlips
import id.nearyou.app.admin.routes.adminReferralGrants
import id.nearyou.app.admin.routes.adminRejectedIdentifiers
import id.nearyou.app.admin.routes.adminReportQueue
import id.nearyou.app.admin.routes.adminReportResolution
import id.nearyou.app.admin.routes.adminReservedUsernames
import id.nearyou.app.admin.routes.adminSubscriptionGrace
import id.nearyou.app.admin.routes.adminUserModeration
import id.nearyou.app.admin.routes.adminUsernameOversight
import id.nearyou.app.admin.routes.adminWordlistEditor
import id.nearyou.app.admin.subscriptiongrace.SubscriptionGraceRepository
import id.nearyou.app.admin.usermanagement.UserProfileRepository
import id.nearyou.app.admin.usernameoversight.UsernameOversightRepository
import id.nearyou.app.admin.usernameoversight.UsernameOversightService
import id.nearyou.app.admin.wordlist.WordlistEditRateLimiter
import id.nearyou.app.admin.wordlist.WordlistEditorService
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.health.HealthCheck
import id.nearyou.app.infra.remoteconfig.NoOpRemoteConfigPublisher
import id.nearyou.app.infra.remoteconfig.RemoteConfigPublisher
import id.nearyou.app.infra.repo.JdbcModerationQueueRepository
import id.nearyou.app.infra.repo.JdbcUsernameFlagOverrideRepository
import id.nearyou.app.infra.revenuecatapi.NoOpReferralEntitlementGranter
import id.nearyou.app.infra.revenuecatapi.ReferralEntitlementGranter
import id.nearyou.app.moderation.csam.CsamDetectionService
import id.nearyou.app.moderation.csam.CsamMetadataEncryptor
import id.nearyou.app.moderation.csam.CsamRepository
import id.nearyou.data.repository.UsernameFlagOverrideRepository
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.http.content.staticResources
import io.ktor.server.pebble.Pebble
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.pebbletemplates.pebble.extension.AbstractExtension
import io.pebbletemplates.pebble.loader.ClasspathLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import java.time.Instant
import javax.sql.DataSource

// ---------------------------------------------------------------------------
// admin-login-argon2-totp — Admin #3 auth gate.
//
// This module mounts the /admin/ route subtree behind a cookie-based session
// + CSRF gate (Argon2id password + TOTP + AES-GCM-decrypted-secret →
// __Host-admin_session cookie with deterministic CSRF derivation from the
// session token). The auth gate replaces the Admin #2 KTOR_ENV mount guard
// + per-request WARN log — those scaffold-validation crutches are gone in
// this change.
//
// Route layout:
//   /admin             — GET → 302 /admin/ — UNAUTHENTICATED (no content)
//   /admin/login       — GET (form) + POST (auth) — UNAUTHENTICATED
//   /admin/login/passkey — POST — UNAUTHENTICATED, CSRF-exempt; the second step of
//                       an account with a passkey, authorized by its single-use challenge
//   /admin/logout, /admin/security/... — AUTHENTICATED + CSRF-required, and reachable
//                       without the passkey an environment requires (ADMIN_ENROLLING_AUTH_NAME)
//   /admin/enroll/{token} — GET + POST — UNAUTHENTICATED, CSRF-exempt; the
//                       single-use enrollment link is the credential
//   /admin/static/...  — public vendored assets (HTMX); templates link them with
//                       a ?v=<content hash> query (AdminStaticAssets, #671)
//   /admin/...         — ALL OTHER routes — AUTHENTICATED + CSRF-required
// AdminSecurityHeaders (strict CSP 'self' etc.) goes on every response the host serves.
// The session gate adds Cache-Control: no-store to every authenticated response
// (#660). The seven routes outside it are a closed, reviewed list: a new one must
// be added to AdminCacheControlTest's UNGATED_ADMIN_ROUTES on purpose. The two
// enrollment routes set their own no-store (the page shows a TOTP secret).
//
// Dependencies injected from Application.kt:
//   - dataSource:      backing repositories (admin_users, admin_sessions,
//                      admin_actions_log)
//   - aesKeyProvider:  resolves the AES-256 key from GCP Secret Manager
//                      slot `admin-totp-secret-aes-key` (env-namespaced
//                      via secretKey(env, name)). Lazy — only invoked at
//                      login-verify time.
//   - environmentName: deployment env name (`ktor.environment`) — rendered
//                      uppercased as the layout top-bar env chip
//                      (admin-mockup-parity design.md D6).
// ---------------------------------------------------------------------------
fun Application.admin(
    dataSource: DataSource,
    aesKeyProvider: () -> ByteArray,
    csrfHmacKeyProvider: () -> ByteArray,
    environmentName: String,
    // The shared env-aware limiter backing the POST /admin/login throttle (#532,
    // admin-login "Login POST is throttled per client IP and per submitted email").
    // Deliberately no default: a wiring that forgets it must not compile into an
    // unthrottled login. Tests pass NoOpRateLimiter (or an InMemoryRateLimiter).
    loginRateLimiter: RateLimiter,
    // The IP allowlist over the whole /admin subtree (admin-ip-allowlist). No default, like
    // the limiter above: a wiring that forgets it must not compile into an unguarded panel.
    ipAllowlist: AdminIpAllowlist,
    // The login credential-check concurrency gate (#532 design D11). Production uses
    // the default (one per application); a test holds every permit to observe the shed.
    loginCredentialGate: Semaphore = Semaphore(AdminLoginRoutes.CREDENTIAL_CHECK_PERMITS),
    // Write seam for the Feature Flag Admin panel (admin-feature-flags). Production
    // binds the REST-backed publisher over the firebase-admin-sa credentials; test +
    // unconfigured deploys bind NoOpRemoteConfigPublisher (panel renders read-only) —
    // also the default, so existing admin wiring/tests that omit it stay read-only.
    remoteConfigPublisher: RemoteConfigPublisher = NoOpRemoteConfigPublisher,
    // Request-time evaluation clock for the privacy-flip monitor's IN_WINDOW /
    // OVERDUE classification (admin-privacy-flip-monitor design D3). Production
    // uses the system clock; tests inject a fixed instant for a deterministic
    // classification boundary.
    privacyFlipsClock: () -> Instant = Instant::now,
    // Request-time clock for the hard-delete-queue countdown column
    // (admin-hard-delete-queue). Production uses the system clock; tests inject a
    // fixed instant for a deterministic countdown.
    deletionQueueClock: () -> Instant = Instant::now,
    // The producer single-request processing seam consumed by the Data Export Queue
    // trigger (admin-data-export-queue): the SAME pipeline the batch
    // `/internal/data-export-worker` run uses (one export path, two callers). Production
    // passes the in-process `DataExportWorker` constructed in Application.module(); the
    // default is a no-op (returns SKIPPED) so standalone admin wiring still mounts the
    // read surface — a route test that exercises the trigger injects a real worker.
    dataExportProcessor: DataExportSingleProcessor =
        DataExportSingleProcessor { DataExportProcessOutcome.SKIPPED },
    // The SHARED one-shot per-candidate username-override store (admin-premium-
    // username-oversight): the SAME repo the `PATCH /api/v1/user/username` gate
    // consults/consumes — the admin accept side writes approvals through it
    // (upsertApproval). Production passes the single instance constructed in
    // Application.module(); standalone admin wiring (tests) defaults to a fresh
    // JDBC binding (stateless above the connection seam — safe to re-instantiate).
    usernameFlagOverrideRepository: UsernameFlagOverrideRepository = JdbcUsernameFlagOverrideRepository(),
    // CSAM detection-log surface collaborators (admin-csam-detection-log). Production
    // passes the SAME `CsamRepository` / `CsamDetectionService` / `CsamMetadataEncryptor`
    // instances constructed in Application.module() (so the admin-manual takedown shares
    // the exact in-process service sink the CF-Worker webhook uses). Standalone admin
    // wiring (tests) defaults to fresh DB-backed instances; the encryptor defaults to a
    // fail-soft null-key provider — a test exercising the decrypt path injects a key via
    // [csamMetadataEncryptor]. The service's [CsamDetectionService.handleDetection] owns
    // its own transaction, so the takedown route gates the destructive cap pre-flight.
    csamRepository: CsamRepository = CsamRepository(dataSource),
    csamMetadataEncryptor: CsamMetadataEncryptor = CsamMetadataEncryptor { null },
    csamDetectionService: CsamDetectionService =
        CsamDetectionService(
            dataSource = dataSource,
            dbDispatcher = Dispatchers.IO,
            csamRepository = csamRepository,
            moderationQueueRepository = JdbcModerationQueueRepository(),
            encryptor = csamMetadataEncryptor,
            auditLogger = AdminAuditLogger(dataSource),
        ),
    // RC promotional-grant port for the Referral Manual Grant surface
    // (admin-referral-manual-grant). Production passes the SAME granter the
    // referral worker dispatches through (built in Application.module() from the
    // `revenuecat-secret-api-key` slot); standalone admin wiring (tests) defaults
    // to the fail-soft NoOp (audit row still written, RC call skipped).
    referralEntitlementGranter: ReferralEntitlementGranter = NoOpReferralEntitlementGranter,
    // The `/health/ready` probe runner, for the dashboard's health-check card
    // (admin-operational-dashboard "Health-check status widget"). Production binds
    // the SAME probe beans `/health/ready` uses; the default (no checks) omits the card.
    readinessCheck: suspend () -> List<HealthCheck> = { emptyList() },
    // `ADMIN_WEBAUTHN_ORIGIN`: the one origin admin passkeys are bound to
    // (admin-account-security "The relying party comes from one setting and fails
    // closed"). Null = the local default in a local environment, unavailable elsewhere.
    webauthnOrigin: String? = null,
) {
    val adminUserRepository = AdminUserRepository(dataSource)
    val sessionRepository = SessionRepository(dataSource)
    val auditLogger = AdminAuditLogger(dataSource)
    val actionsLogRepository = AdminActionsLogRepository(dataSource)
    val rejectedIdentifierClearRateLimiter = RejectedIdentifierClearRateLimiter(dataSource)
    val rejectedIdentifiersRepository =
        AdminRejectedIdentifiersRepository(dataSource, auditLogger, rejectedIdentifierClearRateLimiter)
    val blockRegistryRepository = AdminBlockRegistryRepository(dataSource)
    val postEditHistoryService = PostEditHistoryService(PostEditHistoryRepository(dataSource))
    val privacyFlipResolveRateLimiter = PrivacyFlipResolveRateLimiter(dataSource)
    val privacyFlipsRepository =
        AdminPrivacyFlipsRepository(dataSource, auditLogger, privacyFlipResolveRateLimiter)
    val reportQueueRepository = ReportQueueRepository(dataSource)
    val moderationQueueListRepository = ModerationQueueListRepository(dataSource)
    val moderationQueueFlagRepository =
        ModerationQueueFlagRepository(dataSource, auditLogger, ModerationQueueFlagRateLimiter())
    val destructiveActionRateLimiter = DestructiveActionRateLimiter(dataSource)
    val reservedUsernameActionRateLimiter = ReservedUsernameActionRateLimiter(dataSource)
    val reservedUsernamesRepository =
        ReservedUsernamesRepository(dataSource, auditLogger, reservedUsernameActionRateLimiter)
    val usernameOversightRateLimiter = UsernameOversightActionRateLimiter(dataSource)
    val usernameOversightRepository = UsernameOversightRepository(dataSource)
    val usernameOversightService =
        UsernameOversightService(
            dataSource = dataSource,
            repository = usernameOversightRepository,
            flagOverrides = usernameFlagOverrideRepository,
            rateLimiter = usernameOversightRateLimiter,
            auditLogger = auditLogger,
        )
    val userModerationRepository =
        UserModerationRepository(dataSource, auditLogger, destructiveActionRateLimiter)
    val userProfileRepository = UserProfileRepository(dataSource)
    val reportResolutionRepository =
        ReportResolutionRepository(
            dataSource,
            auditLogger,
            userModerationRepository,
            destructiveActionRateLimiter,
        )
    // content-moderation-appeal (admin-appeal-review): approve (→ unban) / reject.
    // No destructive-action rate limiter — approve is restorative, reject alters no
    // user state (design D6), so neither is counted by the destructive-action cap.
    val appealReviewRepository = AppealReviewRepository(dataSource, auditLogger)
    val chatRedactionRepository =
        ChatRedactionRepository(dataSource, auditLogger, destructiveActionRateLimiter)
    val graceExpediteRateLimiter = GraceExpediteActionRateLimiter(dataSource)
    val subscriptionGraceRepository =
        SubscriptionGraceRepository(dataSource, auditLogger, graceExpediteRateLimiter)
    val referralGrantActionRateLimiter = ReferralGrantActionRateLimiter(dataSource)
    val referralGrantRepository =
        AdminReferralGrantRepository(
            dataSource,
            referralEntitlementGranter,
            auditLogger,
            referralGrantActionRateLimiter,
        )
    val deletionQueueExpediteRateLimiter = DeletionQueueExpediteRateLimiter(dataSource)
    val deletionQueueRepository =
        DeletionQueueRepository(dataSource, auditLogger, deletionQueueExpediteRateLimiter)
    val dataExportTriggerRateLimiter = DataExportTriggerRateLimiter(dataSource)
    val dataExportQueueRepository =
        DataExportQueueRepository(dataSource, auditLogger, dataExportTriggerRateLimiter, dataExportProcessor)
    val csamKominfoReportRateLimiter = CsamKominfoReportRateLimiter(dataSource)
    val csamMetadataDecryptRateLimiter = CsamMetadataDecryptRateLimiter(dataSource)
    // admin-account-security: own passkeys + sessions, and the passkey sign-in. The
    // relying party is resolved once, so a missing or invalid origin logs its ERROR
    // line at startup.
    val accountSecurityRepository = AccountSecurityRepository(dataSource, auditLogger)
    val passkeyCeremonies = RelyingParty.resolve(environmentName, webauthnOrigin)?.let(::PasskeyCeremonies)
    val needsPasskey = passkeyRequired(environmentName)
    val loginRoutes =
        AdminLoginRoutes(
            adminUserRepository = adminUserRepository,
            sessionRepository = sessionRepository,
            accountSecurity = accountSecurityRepository,
            passkeys = passkeyCeremonies,
            auditLogger = auditLogger,
            aesKeyProvider = aesKeyProvider,
            csrfHmacKeyProvider = csrfHmacKeyProvider,
            rateLimiter = loginRateLimiter,
            credentialGate = loginCredentialGate,
        )
    val logoutRoute = AdminLogoutRoute(sessionRepository, auditLogger)
    // admin-account-management: owner-only account writes + the enrollment link.
    // The enrollment POST hashes inside the SAME credential gate as the login.
    val adminAccountActionRateLimiter = AdminAccountActionRateLimiter(dataSource)
    val adminAccountRepository = AdminAccountRepository(dataSource, auditLogger, adminAccountActionRateLimiter)
    val enrollmentRoutes =
        AdminEnrollmentRoutes(
            repo = adminAccountRepository,
            aesKeyProvider = aesKeyProvider,
            rateLimiter = loginRateLimiter,
            credentialGate = loginCredentialGate,
        )
    // ONE idle-timeout value feeds BOTH the auth provider (enforcement) and
    // the layout's identity-box session line (display) — they must never
    // drift, or the rendered deadline lies about the real cutoff.
    val sessionIdleTimeout = AdminAuthProvider.DEFAULT_IDLE_TIMEOUT
    val layout = AdminLayout(csrfHmacKeyProvider, environmentName, sessionIdleTimeout)
    val indexStatsRepository = AdminIndexStatsRepository(dataSource)
    val featureFlagRateLimiter = FeatureFlagToggleRateLimiter(dataSource)
    val featureFlagService =
        FeatureFlagService(
            publisher = remoteConfigPublisher,
            rateLimiter = featureFlagRateLimiter,
            auditLogger = auditLogger,
            dataSource = dataSource,
        )
    val wordlistEditRateLimiter = WordlistEditRateLimiter(dataSource)
    val wordlistEditorService =
        WordlistEditorService(
            publisher = remoteConfigPublisher,
            rateLimiter = wordlistEditRateLimiter,
            auditLogger = auditLogger,
            dataSource = dataSource,
        )

    // Read once at startup (#671): templates load /admin/static/* only through this
    // global, so a deploy that changes an asset changes its URL past every cache.
    val staticAssets = AdminStaticAssets.load()
    install(Pebble) {
        loader(
            ClasspathLoader().apply {
                prefix = "templates/admin"
            },
        )
        extension(
            object : AbstractExtension() {
                override fun getGlobalVariables(): Map<String, Any> = mapOf(AdminStaticAssets.PEBBLE_GLOBAL to staticAssets.urls)
            },
        )
    }
    install(AdminSecurityHeaders)

    // Use `authentication { }` (NOT `install(Authentication) { }`): the main
    // Application.module() already installs the Authentication plugin for the
    // user-JWT provider (AuthPlugin.installAuth), so a second `install` would
    // throw DuplicatePluginException at module boot. `authentication { }` does
    // `pluginOrNull(Authentication)?.configure(block) ?: install(...)` — it
    // ADDS the admin session provider to the existing plugin in production,
    // and installs fresh when admin() is wired standalone (tests).
    authentication {
        adminAuth(ADMIN_AUTH_NAME) {
            this.sessionRepository = sessionRepository
            this.adminUserRepository = adminUserRepository
            this.idleTimeout = sessionIdleTimeout
            this.passkeyRequired = needsPasskey
        }
        adminAuth(ADMIN_ENROLLING_AUTH_NAME) {
            this.sessionRepository = sessionRepository
            this.adminUserRepository = adminUserRepository
            this.idleTimeout = sessionIdleTimeout
            this.passkeyRequired = false
        }
    }

    routing {
        route("/admin") {
            // On the parent node, so it covers the ungated routes, the session gate and any
            // route added below. Off (the default) installs nothing (admin-ip-allowlist).
            if (ipAllowlist.enabled) install(adminIpAllowlistGuard(ipAllowlist))

            // Bare /admin (no trailing slash) → 302 /admin/ (admin-mockup-parity
            // design.md D1). Outside the authenticate block: the redirect target
            // applies the session gate, so this response discloses nothing.
            get("") {
                call.respondRedirect("/admin/", permanent = false)
            }

            // /admin/login (GET + POST) — outside the authenticate block.
            // The POST endpoint is CSRF-exempt per design.md D7.
            loginRoutes.install(this)

            // /admin/enroll/{token} (GET + POST) — outside the authenticate block and
            // CSRF-exempt like login: the single-use path token is the capability.
            // Sets its own Cache-Control: no-store (admin-account-management D5).
            enrollmentRoutes.install(this)

            // Static assets served from the classpath. Public path-traversal-
            // resistant (Ktor's staticResources uses getResource() which
            // does not resolve `..` segments). Inner path /static + outer
            // route /admin combine to URL /admin/static/<file>. A request naming an
            // outdated ?v= is answered no-store so no cache keeps the mismatch (#671 D5).
            staticResources("/static", AdminStaticAssets.RESOURCE_DIR) {
                modify { resource, call -> staticAssets.markVersionMismatch(call, resource.path.substringAfterLast('/')) }
            }

            // The only routes an admin without a required passkey can use: the page that
            // registers one, and logout. Mount anything else in the block below.
            authenticate(ADMIN_ENROLLING_AUTH_NAME) {
                logoutRoute.install(this)
                accountSecurity(
                    accountSecurityRepository,
                    passkeyCeremonies,
                    auditLogger,
                    layout,
                    needsPasskey,
                    sessionIdleTimeout,
                )
            }

            authenticate(ADMIN_AUTH_NAME) {
                // CSRF gating is performed PER STATE-CHANGING HANDLER via an
                // explicit `AdminCsrfGate.validateCsrf(call, auditLogger)`
                // call at the top of each POST/PUT/PATCH/DELETE handler
                // (see AdminLogoutRoute). A route-pipeline `intercept` was
                // tried first but leaked across sibling routes (the
                // CSRF-exempt POST /admin/login) and mis-ordered against the
                // Authentication phase; the explicit per-handler call is the
                // predictable contract. The shared validateCsrf function IS
                // the "CSRF middleware" — every state-changing admin handler
                // MUST call it first (GET/HEAD/OPTIONS short-circuit to true).
                // Unmapped state-changing paths (e.g. POST /admin/) correctly
                // surface as routing-layer 405s because no handler runs.
                adminIndex(layout, indexStatsRepository, readinessCheck)
                adminActionsLog(actionsLogRepository, layout)
                adminRejectedIdentifiers(rejectedIdentifiersRepository, auditLogger, layout)
                adminBlockRegistry(blockRegistryRepository, layout)
                adminPostEdits(postEditHistoryService, layout)
                adminPrivacyFlips(
                    privacyFlipsRepository,
                    privacyFlipResolveRateLimiter,
                    auditLogger,
                    layout,
                    privacyFlipsClock,
                )
                adminReportQueue(reportQueueRepository, layout)
                adminModerationQueue(moderationQueueListRepository, layout)
                adminModerationQueueFlag(moderationQueueFlagRepository, moderationQueueListRepository, auditLogger, layout)
                adminReportResolution(
                    reportResolutionRepository,
                    reportQueueRepository,
                    moderationQueueListRepository,
                    auditLogger,
                    layout,
                )
                adminAppealReview(appealReviewRepository, auditLogger, layout)
                adminUserModeration(
                    userModerationRepository,
                    userProfileRepository,
                    destructiveActionRateLimiter,
                    auditLogger,
                    layout,
                )
                adminChatRedaction(chatRedactionRepository, auditLogger, layout)
                adminFeatureFlags(featureFlagService, auditLogger, layout)
                adminWordlistEditor(wordlistEditorService, auditLogger, layout)
                adminAccounts(
                    adminAccountRepository,
                    adminAccountActionRateLimiter,
                    auditLogger,
                    layout,
                    sessionIdleTimeout,
                )
                adminReservedUsernames(
                    reservedUsernamesRepository,
                    reservedUsernameActionRateLimiter,
                    auditLogger,
                    layout,
                )
                adminUsernameOversight(
                    usernameOversightRepository,
                    usernameOversightService,
                    auditLogger,
                    layout,
                )
                adminSubscriptionGrace(
                    subscriptionGraceRepository,
                    graceExpediteRateLimiter,
                    auditLogger,
                    layout,
                )
                adminReferralGrants(
                    referralGrantRepository,
                    referralGrantActionRateLimiter,
                    auditLogger,
                    layout,
                )
                adminDeletionQueue(
                    deletionQueueRepository,
                    deletionQueueExpediteRateLimiter,
                    auditLogger,
                    layout,
                    deletionQueueClock,
                )
                adminDataExportQueue(
                    dataExportQueueRepository,
                    dataExportTriggerRateLimiter,
                    auditLogger,
                    layout,
                )
                adminCsam(
                    repo = csamRepository,
                    detectionService = csamDetectionService,
                    encryptor = csamMetadataEncryptor,
                    destructiveRateLimiter = destructiveActionRateLimiter,
                    kominfoRateLimiter = csamKominfoReportRateLimiter,
                    decryptRateLimiter = csamMetadataDecryptRateLimiter,
                    auditLogger = auditLogger,
                    layout = layout,
                    dataSource = dataSource,
                )
            }
        }
    }
}

const val ADMIN_AUTH_NAME = "admin"

/** The session gate without the passkey rule, for the routes that let an admin register one. */
const val ADMIN_ENROLLING_AUTH_NAME = "admin-enrolling"
