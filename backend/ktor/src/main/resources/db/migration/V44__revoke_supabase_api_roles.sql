-- V44: the Supabase API roles (anon, authenticated) hold no privileges in schema public (#547, BARU-B4).
--
-- The backend reads and writes only over JDBC as the role that runs these migrations; nothing
-- uses PostgREST or the Supabase data API. But `anon` is reachable with the publishable key, and
-- every realtime token minted by `/api/v1/realtime/token` is a valid `authenticated` JWT, so
-- whatever either role may read, write or execute in public is reachable through `/rest/v1`;
-- their other privileges are latent there, and no app path needs any of them. Before V44 the
-- repo never stated that posture. A read-only check of staging (2026-12-12) found, on every
-- table and view the migrator owns in public:
--   * no SELECT / INSERT / UPDATE / DELETE, but TRUNCATE, REFERENCES, TRIGGER and MAINTAIN for
--     both roles (Supabase's default privileges for `postgres` in public);
--   * EXECUTE on every app function, through PUBLIC (Postgres's built-in function default);
--   * default privileges that grant the same table privileges, plus UPDATE on sequences, to both
--     roles for anything created later.
-- V44 revokes all of it and changes the defaults, so new objects start with no grant to either
-- role and new functions start with no PUBLIC EXECUTE.
--
-- The PUBLIC EXECUTE part runs everywhere, so the local and CI test lanes see the same function
-- privileges as Supabase (a function a non-owner role calls needs an explicit GRANT EXECUTE in
-- tests too). The API-role part is guarded: those roles exist only on Supabase and in the CI
-- supabase-parity lane (dev/supabase-parity-init.sql); plain Postgres skips it.
-- Re-runnable: REVOKE and ALTER DEFAULT PRIVILEGES are idempotent.
--
-- Limits (docs/05 § Supabase API roles):
--   * Only objects the migrator owns are touched. Objects a Supabase role owns (PostGIS's
--     spatial_ref_sys / geometry_columns / geography_columns and the extension functions, owned
--     by supabase_admin) keep the grants Supabase gave them: only their owner can revoke those.
--     Closing that surface takes removing `public` from the Data API's exposed schemas (docs/05).
--   * ALTER DEFAULT PRIVILEGES has no FOR ROLE on purpose: it targets the role running Flyway,
--     which is the role that creates every app object (`postgres` on staging, via
--     RUN_FLYWAY_ON_STARTUP under DB_USER; it owns all 38 app relations). Once a separate
--     flyway_migrator creates the objects (#657), V44 must be re-applied as that role.
--   * Postgres cannot revoke the built-in PUBLIC EXECUTE per schema, so that default changes for
--     functions the migrator creates in any schema: a role other than the owner needs an explicit
--     GRANT EXECUTE. Trigger functions are unaffected (EXECUTE is checked when a trigger is
--     created, not when it fires).
--   * USAGE on schema public stays (Supabase-managed); without object grants it exposes no app object.

DO $$
DECLARE
    api_roles TEXT;
    relation  TEXT;
    routine   REGPROCEDURE;
BEGIN
    SELECT string_agg(quote_ident(rolname), ', ' ORDER BY rolname)
      INTO api_roles
      FROM pg_roles
     WHERE rolname IN ('anon', 'authenticated');

    -- Every environment: functions the migrator creates later, and the app routines it owns now,
    -- are not executable by PUBLIC (nor the API roles). Extension members keep their own ACLs.
    ALTER DEFAULT PRIVILEGES REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
    FOR routine IN
        SELECT p.oid::regprocedure
          FROM pg_proc p
         WHERE p.pronamespace = 'public'::regnamespace
           AND pg_get_userbyid(p.proowner) = current_user
           AND NOT EXISTS (
                   SELECT 1 FROM pg_depend d
                    WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e'
               )
    LOOP
        EXECUTE format('REVOKE ALL ON ROUTINE %s FROM PUBLIC', routine)
             || coalesce(', ' || api_roles, '');
    END LOOP;

    IF api_roles IS NULL THEN
        RETURN;
    END IF;

    -- Relations this role owns (tables, views, sequences, ...). Supabase-owned ones are out of its
    -- reach: REVOKE on them would only warn, or fail where this role holds no privilege at all.
    FOR relation IN
        SELECT CASE c.relkind WHEN 'S' THEN 'SEQUENCE ' ELSE 'TABLE ' END || c.oid::regclass::text
          FROM pg_class c
         WHERE c.relnamespace = 'public'::regnamespace
           AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
           AND pg_get_userbyid(c.relowner) = current_user
    LOOP
        EXECUTE format('REVOKE ALL ON %s FROM %s', relation, api_roles);
    END LOOP;

    EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON TABLES FROM ' || api_roles;
    EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON SEQUENCES FROM ' || api_roles;
    EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON FUNCTIONS FROM ' || api_roles;
END $$;
