-- V45: Realtime private-channel joins work again (#661).
--
-- Supabase Realtime authorizes a private-channel join by evaluating the SELECT policies on
-- realtime.messages as `authenticated`, with the token's claims in `request.jwt.claims` and the
-- channel topic in `realtime.topic`. V15's participants_can_subscribe read
-- public.conversation_participants in an EXISTS subquery. `authenticated` has no SELECT on that table
-- (staging never granted it, and V44 / #547 rules out every app-table privilege for the API roles).
-- Postgres checks privileges on every table a policy reads, whatever the other conjuncts evaluate to,
-- so every join failed with 42501. Chat messages arrived only through the REST resync on re-entry.
--
-- A table grant is not the fix: RLS is off on app tables, so SELECT for `authenticated` would make the
-- table readable through /rest/v1 with any realtime token. Instead:
--   * private.caller_is_active_participant(conversation) is a SECURITY DEFINER function owned by the
--     migrator, with search_path pinned to ''. Every name in it is schema-qualified, the uuid type too,
--     because pg_temp is still searched first for types. It answers one question about the caller only:
--     is the JWT `sub` an active participant (left_at IS NULL) of that conversation? It takes no member
--     argument, so a caller cannot ask about anyone else.
--   * Schema `private` is not exposed through the Data API and is on no role's search_path
--     (docs/05 § Supabase API Roles).
--   * EXECUTE is revoked from PUBLIC and granted to `authenticated` only. The stored policy needs only
--     that (it calls the function by OID). USAGE on the schema lets `authenticated` name the function,
--     which dev/scripts/realtime-policy-probe.sql needs to re-evaluate the policy; called directly, the
--     function still answers only about the caller. dev/scripts/supabase-api-roles-check.sql fails on
--     any other API-role grant in `private`.
--   * participants_can_subscribe is recreated TO authenticated: regex guard first, then the function.
--     The decision is V15's: shadow-banned participants are allowed (chat-foundation D9), and blocks do
--     not apply (history stays readable after a block; the send path enforces blocks).
--
-- Guards: the schema and function are created on every database. Plain Postgres has no auth.jwt(), but
-- PL/pgSQL resolves names when the function runs, not when it is created. The grants need the
-- `authenticated` role; the policy needs that role and the realtime schema. Both exist only on Supabase
-- and in the CI supabase-parity lane. Re-runnable: IF NOT EXISTS / OR REPLACE, idempotent GRANT and
-- REVOKE, DROP + CREATE POLICY.

CREATE SCHEMA IF NOT EXISTS private;

CREATE OR REPLACE FUNCTION private.caller_is_active_participant(conversation UUID)
    RETURNS BOOLEAN
    LANGUAGE plpgsql
    STABLE
    SECURITY DEFINER
    SET search_path = ''
AS $$
BEGIN
    RETURN EXISTS (
        SELECT 1
          FROM public.conversation_participants cp
         WHERE cp.conversation_id = conversation
           AND cp.user_id = (auth.jwt() ->> 'sub')::pg_catalog.uuid
           AND cp.left_at IS NULL
    );
END;
$$;

REVOKE ALL ON FUNCTION private.caller_is_active_participant(UUID) FROM PUBLIC;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'authenticated') THEN
        RETURN;
    END IF;

    GRANT USAGE ON SCHEMA private TO authenticated;
    GRANT EXECUTE ON FUNCTION private.caller_is_active_participant(UUID) TO authenticated;

    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = 'realtime') THEN
        -- A queued ACCESS EXCLUSIVE request blocks every new join while it waits: fail the migration
        -- (and this boot) fast instead, and let the next start retry.
        SET LOCAL lock_timeout = '5s';
        DROP POLICY IF EXISTS participants_can_subscribe ON realtime.messages;
        CREATE POLICY participants_can_subscribe ON realtime.messages
            FOR SELECT TO authenticated
            USING (
                realtime.topic() ~ '^conversation:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                AND private.caller_is_active_participant((split_part(realtime.topic(), ':', 2))::uuid)
            );
    END IF;
END $$;
