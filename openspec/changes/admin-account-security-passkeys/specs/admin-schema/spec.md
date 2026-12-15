## MODIFIED Requirements

### Requirement: Migration creates `admin_webauthn_challenges` with ceremony CHECK + consumed-guard partial index

The migration SHALL create the `admin_webauthn_challenges` table with the column shape matching [`docs/05-Implementation.md:679-690`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_webauthn_challenges (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id     UUID         REFERENCES admin_users(id) ON DELETE CASCADE,
    challenge    BYTEA        NOT NULL,
    ceremony     VARCHAR(16)  NOT NULL CHECK (ceremony IN ('registration', 'authentication')),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at   TIMESTAMPTZ  NOT NULL,
    consumed_at  TIMESTAMPTZ
);

CREATE INDEX admin_webauthn_challenges_admin_idx   ON admin_webauthn_challenges(admin_id, created_at DESC);
CREATE INDEX admin_webauthn_challenges_cleanup_idx ON admin_webauthn_challenges(expires_at) WHERE consumed_at IS NULL;
```

`admin_id` is nullable at the schema level; both ceremonies that shipped with `admin-account-security` know their admin and set it when the challenge is issued. `consumed_at` is the replay-guard: a challenge MUST be marked consumed by one conditional UPDATE before its response is verified, and MUST stay consumed whether or not verification succeeds, so it allows a single attempt; attempts with `consumed_at IS NOT NULL` MUST be rejected at the application layer.

The `admin_webauthn_challenges_cleanup_idx` partial index uses `WHERE consumed_at IS NULL` — an immutable predicate suitable for the weekly cleanup query (`DELETE FROM admin_webauthn_challenges WHERE expires_at < NOW() - INTERVAL '1 day' AND consumed_at IS NULL`).

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_name = 'admin_webauthn_challenges'`
- **THEN** all seven columns exist with the data types, nullability, and defaults listed above; `admin_id` is nullable

#### Scenario: ceremony CHECK rejects unsupported values

- **WHEN** an INSERT is attempted with `ceremony = 'enrollment'` (not in the allowlist)
- **THEN** Postgres rejects the insert with a `check_violation` error referencing the `admin_webauthn_challenges_ceremony_check` constraint name

#### Scenario: Cleanup partial index exists with canonical predicate

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE indexname = 'admin_webauthn_challenges_cleanup_idx'`
- **THEN** the returned `indexdef` includes `WHERE (consumed_at IS NULL)`

#### Scenario: admin_id is nullable

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `admin_id` omitted, `challenge` set, `ceremony = 'registration'`, `expires_at = NOW() + INTERVAL '5 minutes'`
- **THEN** the insert succeeds (the schema allows a NULL `admin_id`; no shipped ceremony writes one)

#### Scenario: ceremony NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `ceremony` omitted
- **THEN** Postgres rejects the insert with a `not_null_violation` error

#### Scenario: expires_at NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `expires_at` omitted
- **THEN** Postgres rejects the insert with a `not_null_violation` error (replay-window safety: a NULL `expires_at` would mean the challenge never times out, defeating the 5-min TTL design)
