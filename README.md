# nearyou-id

[![CI](https://github.com/aditrioka/nearyou-id/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/aditrioka/nearyou-id/actions/workflows/ci.yml)
[![License: FSL-1.1-ALv2](https://img.shields.io/badge/License-FSL--1.1--ALv2-blue.svg)](LICENSE)

> Location-based social-media MVP for Indonesia (18+ only). Text posts pinned to fuzzed coordinates, nearby discovery, 1:1 chat, freemium with a Premium tier.

**Status:** pre-launch, solo-operator build. The repo is public for transparency, free GitHub Actions minutes, and as a working reference for AI-assisted Kotlin Multiplatform development. External contributions are closed for now (see [Contributing](#contributing)); the [License](#license) section covers what you can and can't do with the source.

---

## What's in this repo

A modular monolith on Kotlin Multiplatform. Module list below is auto-generated from [`settings.gradle.kts`](settings.gradle.kts) + [`dev/module-descriptions.txt`](dev/module-descriptions.txt) — run `dev/scripts/sync-readme.sh --write` to regenerate.

<!-- AUTOGEN:modules:start -->
- `:mobile:app` — KMP + Compose Multiplatform app (Android + iOS, sharing UI in `commonMain`).
- `:backend:ktor` — Ktor server: REST API, scheduled workers, JWT auth, Flyway-managed Postgres schema.
- `:core:data` — pure-JVM repository interfaces and DTOs.
- `:core:domain` — pure-JVM domain interfaces, value types, no vendor SDK imports.
- `:shared:distance` — KMP utilities for great-circle distance + nearby-radius math, shared by mobile and backend.
- `:shared:resources` — KMP brand resources via Compose Multiplatform Resources: `NearYouColorScheme` + `NearYouTypography` (Plus Jakarta Sans) + brand logo variants + foundational Bahasa Indonesia strings consumed by `:mobile:app`.
- `:shared:tmp` — scratch placeholder for KMP boilerplate; will be split into real `:shared:<name>` modules as features are built.
- `:infra:admob` — Mobile (KMP: Android + iOS) Google Mobile Ads + UMP consent seam (`mobile-admob-ads-foundation`). Owns the vendor-free `AdProvider` interface + `NativeAdContent`/`ConsentState`/`AdRequestMode` models + the `NativeAdSurface` platform native-ad rendering composable, and fences the Google Mobile Ads / UMP SDKs to `AndroidAdProvider` (Gradle) + `IosAdProvider` (cocoapods cinterop). Consumed by `:mobile:app` (interface only, invariant #16).
- `:infra:amplitude` — Mobile (KMP: Android + iOS) product-analytics seam (`mobile-amplitude-analytics`). Vendor-SDK-free Amplitude HTTP V2 wrapper: owns the `AnalyticsTracker` interface + `NoOpAnalyticsTracker` + `AmplitudeAnalyticsTracker` (dedicated no-Auth Ktor client, fail-soft). Consent gating lives in `:mobile:app`'s decorator; consumed by `:mobile:app`.
- `:infra:cloud-vision` — Google Cloud Vision Safe Search wrapper (`premium-image-upload-pipeline`); fences the Vision SDK behind the `ImageModerator` interface returning a plain `SafeSearchVerdict`, fail-soft `NoOpImageModerator` when the credential is unset.
- `:infra:cloudflare-images` — Cloudflare Images server-side upload via raw Ktor client (`premium-image-upload-pipeline`); owns the `ImageStore` interface + `CloudflareImageStore` (Cloudflare has no JVM SDK), fail-soft `NoOpImageStore` when unconfigured.
- `:infra:fcm` — Firebase Cloud Messaging Admin SDK wrapper; production `NotificationDispatcher` impl, per-platform payload builders, on-send token-prune contract.
- `:infra:oidc` — Google OIDC bearer-token verifier (Auth0 `jwks-rsa` + `java-jwt`) for `/internal/*` endpoints invoked by Cloud Scheduler.
- `:infra:openai-moderation` — OpenAI Moderation API HTTP client (Ktor CIO + kotlinx.serialization). Owns the vendor-agnostic `ModerationClient` interface and the `OpenAiModerationClient` Layer-3 toxicity-classifier binding consumed by `:backend:ktor`'s `Layer3Moderator`. Originally targeted Google Perspective; vendor pivoted to OpenAI mid-implementation due to Perspective sunset.
- `:infra:otel` — OpenTelemetry SDK + OTLP exporter + per-library auto-instrumentation (Ktor server, JDBC, Lettuce, outbound HTTP) for `:backend:ktor`. Owns the `OtelBootstrap.start(env, secrets)` entrypoint, the `withSpan(...)` helper, the `UserIdHasher` helper, and the `SpanRecorder` test fixture.
- `:infra:r2` — Cloudflare R2 (S3-compatible) object storage + 24h presigned download URLs via the AWS SDK for Kotlin (`account-data-export`); owns the vendor-neutral `ObjectStore` interface + `R2ObjectStore`, fail-soft `NoOpObjectStore` when the R2 credentials are unset.
- `:infra:redis` — Lettuce-backed `RateLimiter` + `RedisProbe` implementations; Redis client lifecycle isolated from `:backend:ktor`.
- `:infra:remote-config` — Firebase Remote Config Admin SDK wrapper; isolates the vendor surface for platform-wide tunable config (moderation wordlists, kill switches, runtime parameters). Owns the `RemoteConfigClient` interface + named-FirebaseApp bootstrap.
- `:infra:resend` — Resend transactional-email sender via raw Ktor client (`account-data-export`; Resend has no JVM SDK); owns the vendor-neutral `EmailSender` interface + `ResendEmailSender` (idempotency-key + 5xx retry), fail-soft `NoOpEmailSender` when the API key is unset.
- `:infra:revenuecat` — Mobile (KMP: Android + iOS) RevenueCat purchase + entitlement seam for the paywall (`mobile-paywall-screen`). Owns the vendor-free `PurchaseController` interface + `PaywallPackage`/`OfferingsResult`/`PurchaseResult` domain models and fences the `purchases-kmp` SDK import to `RevenueCatPurchaseController`.
- `:infra:revenuecat-api` — Backend (JVM) RevenueCat v1 client via raw Ktor: grants promotional entitlements (`referral-grant-worker`) and reads whether Premium is still active (`subscription-billing-webhook`); owns the vendor-free `ReferralEntitlementGranter` interface + `RevenueCatPromotionalGranter`, fail-soft `NoOpReferralEntitlementGranter` when the secret API key is unset. Distinct from the mobile-only `:infra:revenuecat` SDK module.
- `:infra:sentry` — Mobile (KMP: Android + iOS) crash + error reporting via the Sentry Kotlin Multiplatform SDK. Owns the vendor-free `CrashReporter` interface + models and fences the Sentry SDK import to the commonMain `SentryCrashReporter` impl (consent-gated, PII-scrubbed via `sendDefaultPii=false` + `beforeSend`; consumed by `:mobile:app`).
- `:infra:sentry-jvm` — Backend (JVM) error reporting via the Sentry Java SDK (`backend-error-reporting`). Vendor-free `SentryBootstrap.start(env, dsn, release)`: attaches a logback `SentryAppender` at ERROR to the root logger (StatusPages 500s + every `log.error`), `call_id` tag, no user, no breadcrumbs, `PiiScrubber` `beforeSend`; blank DSN = no-op. Distinct from the mobile-only KMP `:infra:sentry`.
- `:infra:supabase` — Supabase-vendor-specific code: JDBC repos (users, posts, moderation, etc.) backed by HikariCP + Supabase Postgres; Realtime broadcast publish (`SupabaseBroadcastChatClient` per `chat-realtime-broadcast`).
- `:infra:supabase-realtime` — Mobile (KMP: Android + iOS) Supabase Realtime SUBSCRIBE client for 1:1 chat live-append (`mobile-chat-screen`). Owns the vendor-free `ChatRealtimeSubscriber` interface + `ChatMessageInbound` model + `RealtimeTokenProvider` seam and fences the supabase-kt SDK import to `SupabaseChatRealtimeSubscriber`.
- `:lint:detekt-rules` — project-specific Detekt rules enforcing safety invariants (block-exclusion joins, shadow-ban view reads, raw `X-Forwarded-For` bans, Redis hash-tag scoping, etc.).
<!-- AUTOGEN:modules:end -->

Plus [`iosApp/`](iosApp/) — the Xcode entry point that consumes the `ComposeApp` framework emitted by `:mobile:app`.

## Stack

| Layer | Tech |
|---|---|
| Mobile | Kotlin Multiplatform, Compose Multiplatform |
| Backend | Ktor (Netty), Koin, Flyway, HikariCP, kotlinx.serialization, Auth0 java-jwt + jwks-rsa |
| Storage | Postgres + PostGIS (Supabase managed in staging/prod), Redis (Upstash for staging/prod, local Compose for dev) |
| Auth | Self-issued RS256 JWTs, Google / Apple Sign-In on the way in, Supabase JWTs for Realtime channel access |
| Hosting | GCP Cloud Run + Cloud Scheduler, Cloudflare in front, R2 for media |
| Observability | Sentry (errors), Cloud Logging (structured app logs), OpenTelemetry-shaped probes |
| CI | GitHub Actions — ktlint, Detekt, JVM tests against a Postgres + Redis service container |

## Documentation map

The README is the elevator pitch; the load-bearing context lives in three places in this repo:

- [`docs/00-README.md`](docs/00-README.md) → master design doc: principles + cross-reference map. Start here for product intent, architecture, security/privacy posture, and roadmap. [`docs/11-Engineering-Standards.md`](docs/11-Engineering-Standards.md) is the architectural baseline every change conforms to (state/nav/data contracts, backend layering, Definition of Done).
- [`openspec/specs/`](openspec/specs) → 42 capability specs in OpenSpec format (regenerate count from `ls openspec/specs/ | wc -l` if drift suspected); every shipped feature has a spec describing requirements, scenarios, and invariants. [`openspec/changes/archive/`](openspec/changes/archive) is a chronological log of every landed change proposal, including rejected alternatives and reconciliation notes.
- [`CLAUDE.md`](CLAUDE.md) → project instructions for AI agents (Claude Code, GitHub Action): the critical invariants (shadow-ban safety, block enforcement, spatial fuzzing, rate-limit conventions, RLS policies) and the change-delivery workflow. A fast onboarding read for humans too.

## Local development

Everything for running the backend locally is in [`dev/README.md`](dev/README.md). The short version:

```sh
# 1. Start Postgres + Redis via Compose.
cd dev && cp .env.example .env
./scripts/generate-rsa-keypair.sh >> .env
echo "SUPABASE_JWT_SECRET=$(openssl rand -base64 32)" >> .env
docker compose --env-file .env up -d
cd ..

# 2. Run migrations.
set -a; . dev/.env; set +a
./gradlew :backend:ktor:processResources :backend:ktor:flywayMigrate --no-configuration-cache

# 3. Run the backend.
./gradlew :backend:ktor:run

# Optional: seed a test user.
dev/scripts/seed-test-user.sh --google-id-hash $(printf '%s' 'fake-google-sub' | shasum -a 256 | cut -d' ' -f1)
```

## Build commands

```sh
# Backend
./gradlew :backend:ktor:run
./gradlew :backend:ktor:test

# Android
./gradlew :mobile:app:assembleDebug

# iOS — open iosApp/ in Xcode and run, or use the IDE run configuration.

# Whole-project lint + test (matches CI).
./gradlew ktlintCheck detekt :backend:ktor:test :infra:oidc:test :lint:detekt-rules:test
```

## License

[FSL-1.1-ALv2](LICENSE) — Functional Source License, version 1.1, with Apache-2.0 future grant.

In plain language:

- ✅ You **may** read the source, fork for personal study, run it locally, contribute non-commercially, or use it for non-commercial education and research.
- ❌ You **may not** make this software (or substantially-similar functionality) available to others as part of a commercial product or service that competes with nearyou-id.
- ⏳ Two years after each commit lands, that commit is automatically re-licensed to **Apache License 2.0** — fully open source. The commercial restriction sunsets; nothing is locked up forever.

This balances "public for transparency + free CI" with a pre-launch consumer product. See [LICENSE](LICENSE) for the canonical text.

## Contributing

Not currently accepting external pull requests — this is a single-operator MVP and the change-delivery workflow assumes one author. If you spot a security issue, please open a private security advisory through GitHub rather than a public issue.

---

Built with [Claude Code](https://claude.com/claude-code) and the [Anthropic SDK](https://docs.anthropic.com).
