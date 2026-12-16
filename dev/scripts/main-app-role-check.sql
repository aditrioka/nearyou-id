-- main_app runtime-role posture check (V47, #657, database-role-separation). Read-only: one row, `ok` last.
--
-- Any role that can read the catalogs may run it (staging through the Supabase MCP, the CI
-- supabase-parity lane, MigrationV47SmokeTest). "The migrator" is the owner of
-- public.flyway_schema_history. App objects = what the migrator owns in schema public, extension
-- members excluded (V47's loop). `ok` is true when `main_app` exists and:
--   * has no elevated attribute (SUPERUSER, CREATEDB, CREATEROLE, REPLICATION, BYPASSRLS), is a
--     member of no role and owns nothing in this database;
--   * holds CREATE on no schema and on no database;
--   * holds SELECT, INSERT, UPDATE and DELETE on every app table, SELECT on every app view,
--     USAGE and SELECT on every app sequence and EXECUTE on every app routine;
--   * holds SELECT and INSERT only on admin_actions_log and deletion_log (V50), and nothing on
--     flyway_schema_history;
--   * has no TRUNCATE, REFERENCES, TRIGGER or MAINTAIN (PG17) grant on any relation, and no grant
--     on a relation outside public;
--   * the migrator's default privileges in public give it the same on tables, sequences and
--     functions created later.
WITH me AS (
    SELECT relowner AS oid FROM pg_class WHERE oid = 'public.flyway_schema_history'::regclass
), r AS (
    SELECT oid, rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls AS elevated
      FROM pg_roles
     WHERE rolname = 'main_app'
), app AS (
    SELECT c.oid, c.relkind
      FROM pg_class c, me
     WHERE c.relnamespace = 'public'::regnamespace
       AND c.relowner = me.oid
       AND c.relkind IN ('r', 'p', 'v', 'm', 'S')
       AND c.relname NOT IN ('admin_actions_log', 'deletion_log', 'flyway_schema_history')
       AND NOT EXISTS (
               SELECT 1 FROM pg_depend d
                WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e'
           )
), routines AS (
    SELECT p.oid
      FROM pg_proc p, me
     WHERE p.pronamespace = 'public'::regnamespace
       AND p.proowner = me.oid
       AND NOT EXISTS (
               SELECT 1 FROM pg_depend d
                WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e'
           )
), defaults AS (
    -- The privileges the migrator's default ACL in public gives main_app, per object type.
    SELECT d.defaclobjtype AS objtype, string_agg(a.privilege_type, ',' ORDER BY a.privilege_type) AS privileges
      FROM pg_default_acl d, aclexplode(d.defaclacl) a, me, r
     WHERE d.defaclrole = me.oid
       AND d.defaclnamespace = 'public'::regnamespace
       AND a.grantee = r.oid
     GROUP BY d.defaclobjtype
), checks AS (
    SELECT
        (SELECT count(*) FROM r) = 1 AS role_exists,
        COALESCE((SELECT elevated FROM r), false) AS elevated,
        (SELECT count(*) FROM pg_auth_members m, r WHERE m.member = r.oid) AS memberships,
        (SELECT count(*) FROM pg_shdepend s, r WHERE s.refobjid = r.oid AND s.deptype = 'o') AS owned_objects,
        (SELECT count(*) FROM pg_namespace n, r WHERE has_schema_privilege(r.oid, n.oid, 'CREATE')) AS create_schemas,
        (SELECT count(*) FROM pg_database d, r WHERE has_database_privilege(r.oid, d.oid, 'CREATE')) AS create_databases,
        (SELECT count(*) FROM app, r WHERE app.relkind IN ('r', 'p')
            AND NOT (has_table_privilege(r.oid, app.oid, 'SELECT') AND has_table_privilege(r.oid, app.oid, 'INSERT')
                     AND has_table_privilege(r.oid, app.oid, 'UPDATE') AND has_table_privilege(r.oid, app.oid, 'DELETE')))
            AS tables_missing_dml,
        (SELECT count(*) FROM app, r WHERE app.relkind IN ('v', 'm')
            AND NOT has_table_privilege(r.oid, app.oid, 'SELECT')) AS views_missing_select,
        (SELECT count(*) FROM app, r WHERE app.relkind = 'S'
            AND NOT (has_sequence_privilege(r.oid, app.oid, 'USAGE') AND has_sequence_privilege(r.oid, app.oid, 'SELECT')))
            AS sequences_missing_usage,
        (SELECT count(*) FROM routines, r WHERE NOT has_function_privilege(r.oid, routines.oid, 'EXECUTE'))
            AS routines_missing_execute,
        COALESCE((SELECT has_table_privilege(r.oid, 'public.admin_actions_log', 'SELECT')
                     AND has_table_privilege(r.oid, 'public.admin_actions_log', 'INSERT')
                     AND NOT has_table_privilege(r.oid, 'public.admin_actions_log', 'UPDATE')
                     AND NOT has_table_privilege(r.oid, 'public.admin_actions_log', 'DELETE')
                     AND NOT has_table_privilege(r.oid, 'public.admin_actions_log', 'TRUNCATE')
                    FROM r), false) AS audit_log_append_only,
        COALESCE((SELECT has_table_privilege(r.oid, 'public.deletion_log', 'SELECT')
                     AND has_table_privilege(r.oid, 'public.deletion_log', 'INSERT')
                     AND NOT has_table_privilege(r.oid, 'public.deletion_log', 'UPDATE')
                     AND NOT has_table_privilege(r.oid, 'public.deletion_log', 'DELETE')
                     AND NOT has_table_privilege(r.oid, 'public.deletion_log', 'TRUNCATE')
                    FROM r), false) AS deletion_log_append_only,
        COALESCE((SELECT NOT (has_table_privilege(r.oid, 'public.flyway_schema_history', 'SELECT')
                              OR has_table_privilege(r.oid, 'public.flyway_schema_history', 'INSERT')
                              OR has_table_privilege(r.oid, 'public.flyway_schema_history', 'UPDATE')
                              OR has_table_privilege(r.oid, 'public.flyway_schema_history', 'DELETE')
                              OR has_table_privilege(r.oid, 'public.flyway_schema_history', 'TRUNCATE'))
                    FROM r), false) AS flyway_history_none,
        (SELECT count(*) FROM pg_class c, aclexplode(c.relacl) a, r
          WHERE a.grantee = r.oid
            AND (c.relnamespace <> 'public'::regnamespace
                 OR a.privilege_type IN ('TRUNCATE', 'REFERENCES', 'TRIGGER', 'MAINTAIN'))) AS excess_grants,
        (SELECT privileges FROM defaults WHERE objtype = 'r') AS default_tables,
        (SELECT privileges FROM defaults WHERE objtype = 'S') AS default_sequences,
        (SELECT privileges FROM defaults WHERE objtype = 'f') AS default_functions
)
SELECT
    *,
    role_exists
        AND NOT elevated
        AND memberships = 0
        AND owned_objects = 0
        AND create_schemas = 0
        AND create_databases = 0
        AND tables_missing_dml = 0
        AND views_missing_select = 0
        AND sequences_missing_usage = 0
        AND routines_missing_execute = 0
        AND audit_log_append_only
        AND deletion_log_append_only
        AND flyway_history_none
        AND excess_grants = 0
        AND default_tables IS NOT DISTINCT FROM 'DELETE,INSERT,SELECT,UPDATE'
        AND default_sequences IS NOT DISTINCT FROM 'SELECT,USAGE'
        AND default_functions IS NOT DISTINCT FROM 'EXECUTE' AS ok
  FROM checks;
