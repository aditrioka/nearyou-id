-- V47: the main API runs as `main_app`, a role that owns nothing (#657, database-role-separation).
--
-- Until V47 the serving process connected as the role that owns every app object and runs these
-- migrations (`postgres` on Supabase). The owner can switch off the V43 audit-log guard with DDL
-- (DISABLE/DROP TRIGGER, CREATE OR REPLACE FUNCTION) and, on Supabase, with
-- `SET session_replication_role = replica` (supautils allows it to the privileged `postgres`).
-- The main pool now connects as `main_app` (MAIN_APP_DB_CONNECTION_STRING), and Flyway runs in a
-- pre-deploy Cloud Run Job on the owner credentials, which the serving revision no longer holds.
-- The migrator stays `postgres` on Supabase (logically `flyway_migrator`): supautils gives the
-- realtime.messages policy grants to that role only (V45), and whichever role migrates holds DDL.
--
-- What `main_app` gets (objects in schema public that the migrating role owns, extension members
-- excluded, the same loop shape as V44):
--   * DML on every table, except admin_actions_log (SELECT + INSERT only: the main pool writes
--     audit rows for CSAM takedowns, data exports and orphan cleanup) and flyway_schema_history
--     (nothing);
--   * SELECT on views, USAGE + SELECT on sequences, EXECUTE on routines (V44 took PUBLIC EXECUTE
--     away; trigger functions need none, a future non-trigger helper will).
-- Default privileges of the migrating role in public grant the same on objects later migrations
-- create, so a new table never leaves the runtime without access. A later migration that adds a
-- table the runtime must not write revokes it there. No FOR ROLE, as in V44: the defaults belong
-- to the role running Flyway, the role that creates every app object.
--
-- The role is created NOLOGIN when absent. LOGIN and the password are operational
-- (dev/scripts/provision-main-app-staging.sh, from Secret Manager; the test bootstrap locally), so no
-- credential is in this file. Role attributes are left at CREATE ROLE's defaults (no SUPERUSER,
-- CREATEDB, CREATEROLE, REPLICATION, BYPASSRLS); ALTER ROLE … NOSUPERUSER would fail on Supabase,
-- where only a superuser may name that attribute, so an existing `main_app` that carries one of
-- them, or is a member of any role, fails this migration instead. `main_app` owns nothing, has no CREATE on public
-- (PUBLIC holds USAGE only there) and is no member of supabase_privileged_role, so it cannot run DDL
-- on app objects or set session_replication_role.
--
-- Re-runnable: CREATE ROLE is guarded, GRANT / REVOKE / ALTER DEFAULT PRIVILEGES converge.

DO $$
DECLARE
    relation RECORD;
    routine  REGPROCEDURE;
BEGIN
    BEGIN
        CREATE ROLE main_app NOLOGIN;
    EXCEPTION WHEN duplicate_object OR unique_violation THEN
        NULL; -- exists already (provisioned first, a re-run, or another database in the cluster)
    END;

    -- An existing main_app must be the plain role this split relies on: refuse one that was
    -- elevated or made a member of another role, rather than grant on top of it.
    IF EXISTS (SELECT 1 FROM pg_roles
                WHERE rolname = 'main_app'
                  AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls))
       OR EXISTS (SELECT 1 FROM pg_auth_members WHERE member = 'main_app'::regrole) THEN
        RAISE EXCEPTION 'main_app has an elevated attribute or a role membership; fix the role, then re-run V47';
    END IF;

    GRANT USAGE ON SCHEMA public TO main_app;

    FOR relation IN
        SELECT c.oid::regclass::text AS name, c.relkind
          FROM pg_class c
         WHERE c.relnamespace = 'public'::regnamespace
           AND c.relkind IN ('r', 'p', 'v', 'm', 'S')
           AND pg_get_userbyid(c.relowner) = current_user
           AND c.relname NOT IN ('admin_actions_log', 'flyway_schema_history')
           AND NOT EXISTS (
                   SELECT 1 FROM pg_depend d
                    WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e'
               )
    LOOP
        EXECUTE format(
            CASE relation.relkind
                WHEN 'S' THEN 'GRANT USAGE, SELECT ON SEQUENCE %s TO main_app'
                WHEN 'v' THEN 'GRANT SELECT ON TABLE %s TO main_app'
                WHEN 'm' THEN 'GRANT SELECT ON TABLE %s TO main_app'
                ELSE 'GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE %s TO main_app'
            END,
            relation.name
        );
    END LOOP;

    GRANT SELECT, INSERT ON admin_actions_log TO main_app;
    REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM main_app;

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
        EXECUTE format('GRANT EXECUTE ON ROUTINE %s TO main_app', routine);
    END LOOP;

    ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO main_app;
    ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO main_app;
    ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT EXECUTE ON FUNCTIONS TO main_app;
END $$;
