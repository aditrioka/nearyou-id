-- Supabase-parity starting state for the CI `migrate-supabase-parity` job.
-- This SQL is applied to a fresh `postgis/postgis:17-3.5` DB BEFORE Flyway
-- runs, to mirror the conditions on a freshly-provisioned Supabase project:
--
--   1. PostGIS (and friends) are INSTALLED but NOT ENABLED. The postgis image
--      auto-enables them via its entrypoint, which hides migrations that
--      forgot to `CREATE EXTENSION`. Dropping them here forces each migration
--      to enable what it needs. See V4 incident (PR #8).
--
--   2. A `realtime` schema exists with enough surface (`realtime.messages`,
--      `realtime.topic()`) for Supabase realtime RLS policies to COMPILE.
--      Plain Postgres has no realtime schema, so CI test jobs silently
--      skipped V2's RLS DO-block — hiding a broken reference to a
--      not-yet-created table. See V2 incident (PR #7).
--
--   3. An `auth.jwt()` stub for the same reason — policy bodies on Supabase
--      typically reference `auth.jwt()`. Both stubs use Supabase's own bodies
--      (they read the `realtime.topic` / `request.jwt.claims` settings), and
--      `authenticated` gets the realtime/auth access Supabase gives it, so the
--      lane can run dev/scripts/realtime-policy-probe.sql as `authenticated`
--      after Flyway: a policy that reads a table `authenticated` cannot SELECT
--      fails it (#661).
--
--   4. The Supabase API roles `anon` / `authenticated` (plus `service_role`) exist,
--      with USAGE on schema public and default privileges of `postgres` that grant them
--      everything on new tables, sequences and functions in public (the most permissive
--      Supabase default). Plain Postgres has no such roles, so the test lane skips V44's
--      guarded REVOKE; here it runs, and the CI step after Flyway fails the lane unless
--      dev/scripts/supabase-api-roles-check.sql reports `ok` (#547).
--
-- This is a simulation, not a snapshot. Anything Supabase enables by default
-- that our migrations might depend on should be added here so CI catches
-- the gap before a broken deploy does.

DROP EXTENSION IF EXISTS postgis_topology CASCADE;
DROP EXTENSION IF EXISTS postgis CASCADE;
DROP EXTENSION IF EXISTS "uuid-ossp" CASCADE;
DROP EXTENSION IF EXISTS btree_gist CASCADE;

CREATE SCHEMA IF NOT EXISTS realtime;

CREATE TABLE IF NOT EXISTS realtime.messages (
    id BIGSERIAL PRIMARY KEY,
    topic TEXT NOT NULL DEFAULT ''
);
ALTER TABLE realtime.messages ENABLE ROW LEVEL SECURITY;

CREATE OR REPLACE FUNCTION realtime.topic()
    RETURNS TEXT
    LANGUAGE SQL
    STABLE
    AS $$ SELECT nullif(current_setting('realtime.topic', true), '')::TEXT $$;

CREATE SCHEMA IF NOT EXISTS auth;

CREATE OR REPLACE FUNCTION auth.jwt()
    RETURNS JSONB
    LANGUAGE SQL
    STABLE
    AS $$
        SELECT coalesce(
            nullif(current_setting('request.jwt.claim', true), ''),
            nullif(current_setting('request.jwt.claims', true), '')
        )::JSONB
    $$;

DO $$
DECLARE
    api_role TEXT;
BEGIN
    FOREACH api_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = api_role) THEN
            EXECUTE format('CREATE ROLE %I NOLOGIN', api_role);
        END IF;
    END LOOP;
END $$;

GRANT USAGE ON SCHEMA public TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON SEQUENCES TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON FUNCTIONS TO anon, authenticated, service_role;

-- Supabase's realtime/auth access for `authenticated` (staging, 2026-12-13). The stub functions keep
-- the built-in PUBLIC EXECUTE: they are created before V44 changes the default.
GRANT USAGE ON SCHEMA realtime, auth TO authenticated;
GRANT SELECT, INSERT ON realtime.messages TO authenticated;
