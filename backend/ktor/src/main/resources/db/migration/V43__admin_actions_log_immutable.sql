-- V43: admin_actions_log is append-only, enforced in the database (#546, BARU-B3).
--
-- Until V43 immutability was role-level only: `REVOKE UPDATE, DELETE ON
-- admin_actions_log FROM admin_app` (dev/scripts/admin-app-grants.sql). That binds
-- connections made as `admin_app` and nothing else — the main API role (the table
-- owner) could still rewrite or erase audit rows. These triggers reject UPDATE,
-- DELETE and TRUNCATE for every role, so no DML can alter the log. What remains is
-- the owner's DDL (DISABLE/DROP TRIGGER, ALTER TABLE), which application code never
-- issues; removing it from the runtime role is the main_app/migrator split (#657).
--
-- Break-glass (an approved retention purge, never application code): the table
-- owner runs `ALTER TABLE admin_actions_log DISABLE TRIGGER admin_actions_log_immutable`
-- in a reviewed one-off and re-enables it after. Superuser sessions (local/CI test
-- cleanup only) may instead `SET session_replication_role = replica`, which skips
-- ordinary triggers; Supabase's `postgres` role is not allowed to set it.
--
-- FK note: admin_actions_log.admin_id → admin_users(id) is NO ACTION (V16), so no
-- cascade ever updates or deletes a log row. The "admin-user FKs ON DELETE SET NULL"
-- invariant covers operational tables only and is unaffected.
--
-- Idempotent (CREATE OR REPLACE / DROP IF EXISTS) so a staging branch-deploy
-- re-apply converges.

CREATE OR REPLACE FUNCTION admin_actions_log_reject_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'admin_actions_log is append-only: % rejected', TG_OP;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS admin_actions_log_immutable ON admin_actions_log;
CREATE TRIGGER admin_actions_log_immutable
    BEFORE UPDATE OR DELETE ON admin_actions_log
    FOR EACH ROW EXECUTE FUNCTION admin_actions_log_reject_mutation();

DROP TRIGGER IF EXISTS admin_actions_log_no_truncate ON admin_actions_log;
CREATE TRIGGER admin_actions_log_no_truncate
    BEFORE TRUNCATE ON admin_actions_log
    FOR EACH STATEMENT EXECUTE FUNCTION admin_actions_log_reject_mutation();
