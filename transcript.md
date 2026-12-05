# #619 local before/after: forged client-IP headers vs the stored admin audit IP

Local Ktor on :8183 (KTOR_ENV=test), fresh PostGIS + Redis containers. Each build gets the same four failed
admin logins (inactive admin, so each writes an `admin_actions_log` row with `ip = call.clientIp`, the same
value every IP-axis limiter keys on). `203.0.113.x` stands in for the hop Google's front end appends.

| case | request headers |
|---|---|
| A | `X-Forwarded-For: 6.6.6.6, 203.0.113.10` (forged first entry) |
| B | `CF-Connecting-IP: 7.7.7.7`, `X-Forwarded-For: 203.0.113.11` (no secret header) |
| C | `CF-Connecting-IP: 8.8.4.4`, `X-Origin-Verify: <local secret>`, `X-Forwarded-For: 203.0.113.12` |
| D | `CF-Connecting-IP: 9.9.9.9`, `X-Origin-Verify: not-the-secret`, `X-Forwarded-For: 203.0.113.13` |

Builds: **before** = main @ 81db2a53; **after** = this branch @ 868c5a12 with a
throwaway `CLOUDFLARE_ORIGIN_SECRET`; **after-unset** = this branch with the slot unset (fail-soft).

### before

| case | stored admin_actions_log.ip |
|---|---|
| A | 6.6.6.6 |
| B | 7.7.7.7 |
| C | 8.8.4.4 |
| D | 9.9.9.9 |

Boot line: none (main has no origin-secret gate).

### after

| case | stored admin_actions_log.ip |
|---|---|
| A | 203.0.113.10 |
| B | 203.0.113.11 |
| C | 8.8.4.4 |
| D | 203.0.113.13 |

Boot line: none (the slot is set).

### after-unset

| case | stored admin_actions_log.ip |
|---|---|
| A | 203.0.113.10 |
| B | 7.7.7.7 |
| C | 8.8.4.4 |
| D | 9.9.9.9 |

Boot line: `event=client_ip_origin_secret_unset slot=cloudflare-origin-secret cf_connecting_ip=unverified` (level: WARN; `KTOR_ENV=test`, so WARN. Staging and production log it at ERROR.)

## What this shows

- **Before (main):** every forged value is stored, so a client that skips Cloudflare picks its own limiter bucket and audit IP. This is #530.
- **After (secret set):** only case C (`CF-Connecting-IP` together with the right `X-Origin-Verify`) keeps its `CF-Connecting-IP`. Cases A, B and D fall back to the rightmost `X-Forwarded-For` hop. A wrong secret (D) is treated the same as no secret (B).
- **After, slot unset:** fail-soft. `CF-Connecting-IP` is still trusted (B, D) and the boot line flags it. The `X-Forwarded-For` fix does not depend on the slot: case A already stores the appended hop.
- The stored `ip` is `call.clientIp`, the value every IP-axis limiter hashes into its key (signin, signup, refresh, health, admin login, CSAM webhook).

Screenshots: the admin **Audit log** page (`/admin/actions-log`) after each build. Rows are newest first; the user-agent column names the build and case.
