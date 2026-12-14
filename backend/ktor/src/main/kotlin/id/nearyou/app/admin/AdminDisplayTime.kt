package id.nearyou.app.admin

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The one display stamp every admin page renders a timestamp with: minute
 * precision, always UTC (`2026-06-11 09:42 UTC`, the shape every admin board
 * frame shows), never a host-local interpretation. Shared so the queue, log and
 * lookup surfaces cannot drift apart again (they once mixed this shape with
 * second-precision ISO instants, which also overflowed half-width cards).
 * Display only: audit-log JSON payloads keep their ISO-8601 instants.
 */
internal val ADMIN_TS_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

/**
 * Parse one admin date-filter value: a `YYYY-MM-DD` UTC day (`from` / `to` on the
 * audit log, report queue, rejected identifiers, CSAM log, referral grants and
 * username history). Lenient: blank, malformed or out-of-range → null, so the
 * filter is ignored, never a 4xx/5xx. The 1..9999 year guard is load-bearing:
 * `LocalDate.parse` also accepts ISO extended years (`+300000-01-01`), which bind
 * past Postgres' `timestamptz` range (a 500), and `+999999999-12-31` makes the
 * callers' `plusDays(1)` throw.
 */
internal fun parseAdminDay(raw: String?): LocalDate? =
    raw?.trim()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { it.year in 1..9999 }
