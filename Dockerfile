# syntax=docker/dockerfile:1.7
#
# Multi-stage Dockerfile for the NearYouID Ktor backend.
#
# Stage 1 (`builder`) — run Gradle `installDist` on the full multi-module repo to
# produce a standard Ktor distribution under
# `backend/ktor/build/install/ktor/{bin,lib}`. Gradle cache survives across builds
# via BuildKit cache mounts.
#
# Stage 2 (`runtime`) — Eclipse Temurin 21 JRE on a small Ubuntu Noble base.
# Copies only the installDist output + resources; no Gradle / source / test code
# ships in the final image.
#
# Migrations don't run in the serving container (#657): the deploy runs this image as a
# Cloud Run Job with the `migrate` argument (`/app/bin/ktor migrate`) and the owner
# credentials, then deploys the service, which connects as `main_app` only.

# Base-image pin: the two literal `FROM` tags below (builder JDK + runtime JRE)
# MUST move together; tracked in docs/09-Versions.md. Kept as literal tags rather
# than `ARG` defaults because Dependabot's docker updater only reads literal
# `FROM` lines and never resolves `${ARG}` references.

# ---- builder ---------------------------------------------------------------

FROM eclipse-temurin:21.0.13.1_2-jdk-noble AS builder

WORKDIR /workspace

# Gradle wrapper + settings first so wrapper download + dep resolution caches
# separately from source edits.
COPY gradlew gradlew.bat ./
COPY gradle gradle
COPY settings.gradle.kts build.gradle.kts gradle.properties* ./
COPY gradle/libs.versions.toml gradle/libs.versions.toml

# build-logic must be copied next so convention plugins are available before
# subproject build files resolve.
COPY build-logic build-logic

# Subproject build.gradle.kts files to allow Gradle to compute the full dep graph
# before source copy (improves layer caching).
# NB: `:mobile:app` is intentionally excluded from Docker builds — see
# `settings.gradle.kts` + the `-PincludeMobile=false` flag below. The Android
# plugin it applies would otherwise force Gradle to resolve an Android SDK that
# this JDK-only builder does not ship.
COPY backend/ktor/build.gradle.kts backend/ktor/build.gradle.kts
COPY core/data/build.gradle.kts core/data/build.gradle.kts
COPY core/domain/build.gradle.kts core/domain/build.gradle.kts
COPY infra/cloud-vision/build.gradle.kts infra/cloud-vision/build.gradle.kts
COPY infra/cloudflare-images/build.gradle.kts infra/cloudflare-images/build.gradle.kts
COPY infra/fcm/build.gradle.kts infra/fcm/build.gradle.kts
COPY infra/oidc/build.gradle.kts infra/oidc/build.gradle.kts
COPY infra/openai-moderation/build.gradle.kts infra/openai-moderation/build.gradle.kts
COPY infra/otel/build.gradle.kts infra/otel/build.gradle.kts
COPY infra/r2/build.gradle.kts infra/r2/build.gradle.kts
COPY infra/redis/build.gradle.kts infra/redis/build.gradle.kts
COPY infra/remote-config/build.gradle.kts infra/remote-config/build.gradle.kts
COPY infra/resend/build.gradle.kts infra/resend/build.gradle.kts
COPY infra/revenuecat-api/build.gradle.kts infra/revenuecat-api/build.gradle.kts
COPY infra/sentry-jvm/build.gradle.kts infra/sentry-jvm/build.gradle.kts
COPY infra/supabase/build.gradle.kts infra/supabase/build.gradle.kts
COPY lint/detekt-rules/build.gradle.kts lint/detekt-rules/build.gradle.kts
COPY shared/distance/build.gradle.kts shared/distance/build.gradle.kts
COPY shared/tmp/build.gradle.kts shared/tmp/build.gradle.kts

# Now copy actual sources for the modules the Ktor jar depends on.
COPY backend/ktor/src backend/ktor/src
COPY core/data/src core/data/src
COPY core/domain/src core/domain/src
COPY infra/cloud-vision/src infra/cloud-vision/src
COPY infra/cloudflare-images/src infra/cloudflare-images/src
COPY infra/fcm/src infra/fcm/src
COPY infra/oidc/src infra/oidc/src
COPY infra/openai-moderation/src infra/openai-moderation/src
COPY infra/otel/src infra/otel/src
COPY infra/r2/src infra/r2/src
COPY infra/redis/src infra/redis/src
COPY infra/remote-config/src infra/remote-config/src
COPY infra/resend/src infra/resend/src
COPY infra/revenuecat-api/src infra/revenuecat-api/src
COPY infra/sentry-jvm/src infra/sentry-jvm/src
COPY infra/supabase/src infra/supabase/src
COPY shared/distance/src shared/distance/src
COPY shared/tmp/src shared/tmp/src

# Build Ktor distribution. `installDist` produces `backend/ktor/build/install/ktor/`
# with `bin/ktor` launch script + `lib/*.jar` runtime classpath. We skip tests
# (CI runs them on its own) and keep Gradle + wrapper caches mounted so rebuilds
# only pay for the changed subproject. The mounts persist on a long-lived local
# builder only: on GHA runners they start empty (deploy-staging.yml).
RUN --mount=type=cache,target=/root/.gradle \
    --mount=type=cache,target=/workspace/.gradle \
    ./gradlew :backend:ktor:installDist -x test \
        -PincludeMobile=false \
        --no-daemon --console=plain

# ---- runtime ---------------------------------------------------------------

FROM eclipse-temurin:21.0.13.1_2-jre-noble AS runtime

# Non-root user — Cloud Run doesn't enforce this, but it's a no-cost hardening
# baseline and matches the "least privilege" principle in docs/06-Security-Privacy.md.
RUN useradd --system --uid 10001 --user-group --home /app --shell /usr/sbin/nologin ktor
WORKDIR /app

# Copy distribution output from builder.
COPY --from=builder --chown=ktor:ktor /workspace/backend/ktor/build/install/ktor /app

USER ktor

# Cloud Run default PORT is 8080; application.conf already honours `${?PORT}`.
EXPOSE 8080

# `bin/ktor` is the Gradle-generated launcher script that wires the full classpath
# and calls `id.nearyou.app.ApplicationKt`: `migrate` runs Flyway and exits, anything
# else starts `io.ktor.server.netty.EngineMain`.
ENTRYPOINT ["/app/bin/ktor"]
