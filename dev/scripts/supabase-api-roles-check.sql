-- Supabase API-role posture check (V44, #547). Read-only: one row, `ok` last.
--
-- Any role that can read the catalogs may run it (staging / production, the CI
-- supabase-parity lane, MigrationV44SmokeTest). "The migrator" is the owner of
-- public.flyway_schema_history. `ok` is true when both `anon` and `authenticated` exist and:
--   * neither holds any privilege on any app table, view, sequence or routine in schema public:
--     effective privileges, so a grant through PUBLIC, through a role they are members of, or on
--     a single column all count;
--   * no default privilege of the migrator (global, or for schema public or private) grants them or
--     PUBLIC anything, and functions the migrator creates later start without PUBLIC EXECUTE;
--   * in schema `private` (not exposed through the Data API), neither may execute any routine except
--     `authenticated` on private.caller_is_active_participant(uuid), which the realtime
--     participants_can_subscribe policy calls (V45, #661).
-- App objects = everything in public except extension members. Those (PostGIS catalogs and
-- functions, pg_trgm, ...) are owned by supabase_admin on Supabase, out of the migrator's reach;
-- the Data API exposed-schema setting covers them (docs/05 § Supabase API Roles).
WITH me AS (
    -- The migrator = the owner of Flyway's history table, whichever role runs this check.
    SELECT relowner AS oid FROM pg_class WHERE oid = 'public.flyway_schema_history'::regclass
), api AS (
    SELECT oid, rolname FROM pg_roles WHERE rolname IN ('anon', 'authenticated')
), rels AS (
    SELECT c.oid, c.relkind
      FROM pg_class c
     WHERE c.relnamespace = 'public'::regnamespace
       AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
       AND NOT EXISTS (
               SELECT 1 FROM pg_depend d
                WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e'
           )
), routines AS (
    SELECT p.oid
      FROM pg_proc p
     WHERE p.pronamespace = 'public'::regnamespace
       AND NOT EXISTS (
               SELECT 1 FROM pg_depend d
                WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e'
           )
), checks AS (
    SELECT
        (SELECT count(*) FROM api) AS api_roles,
        (SELECT count(*) FROM rels) AS relations,
        -- (role, relation) pairs with any privilege. MAINTAIN exists from PG17 only (the CI test lane is PG16, the parity lane PG17).
        (SELECT count(*) FROM rels r, api a
          WHERE CASE WHEN r.relkind = 'S'
                     THEN has_sequence_privilege(a.oid, r.oid, 'USAGE,SELECT,UPDATE')
                     ELSE has_table_privilege(a.oid, r.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
                          OR has_any_column_privilege(a.oid, r.oid, 'SELECT,INSERT,UPDATE,REFERENCES')
                          OR CASE WHEN current_setting('server_version_num')::int >= 170000
                                  THEN has_table_privilege(a.oid, r.oid, 'MAINTAIN')
                                  ELSE false END
                END) AS relation_grants,
        (SELECT count(*) FROM routines) AS routines,
        (SELECT count(*) FROM routines f, api a
          WHERE has_function_privilege(a.oid, f.oid, 'EXECUTE')) AS routine_grants,
        -- to_regnamespace is NULL before V45 creates the schema: nothing to count then.
        (SELECT count(*) FROM pg_proc p, api a
          WHERE p.pronamespace = to_regnamespace('private')
            AND has_function_privilege(a.oid, p.oid, 'EXECUTE')
            -- NULL-safe: were the function renamed or dropped, every authenticated grant here would count.
            AND NOT (a.rolname = 'authenticated'
                     AND p.oid IS NOT DISTINCT FROM to_regprocedure('private.caller_is_active_participant(uuid)')))
            AS private_routine_grants,
        (SELECT count(*) FROM pg_default_acl d, aclexplode(d.defaclacl) x
          WHERE d.defaclrole = (SELECT oid FROM me)
            -- global, public and private (V45); storage etc. are Supabase's
            AND d.defaclnamespace IN (0, 'public'::regnamespace, to_regnamespace('private'))
            AND (x.grantee IN (SELECT oid FROM api) OR x.grantee = 0)) AS default_acl_grants,
        -- No global function entry = the built-in default, which grants PUBLIC EXECUTE.
        NOT EXISTS (
            SELECT 1 FROM pg_default_acl d
             WHERE d.defaclrole = (SELECT oid FROM me) AND d.defaclnamespace = 0 AND d.defaclobjtype = 'f'
        ) AS new_functions_public_execute
)
SELECT *,
       api_roles = 2 AND relations > 0
           AND relation_grants = 0 AND routine_grants = 0 AND private_routine_grants = 0
           AND default_acl_grants = 0
           AND NOT new_functions_public_execute AS ok
  FROM checks;
