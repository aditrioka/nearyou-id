-- The backup job's login (#534). pg_read_all_data is all pg_dump needs: SELECT on every table,
-- sequence and view, now and after later migrations, and no write or DDL. It is not the migrator
-- (`postgres`), whose password would let a leaked backup job change or drop the database.
--
-- The password arrives as the session setting backup_app.password (PGOPTIONS), so it is in no
-- statement text a log could keep; a failure re-raises with its SQLSTATE only.
DO $do$
DECLARE
  pw text := current_setting('backup_app.password');
BEGIN
  IF length(pw) < 32 THEN
    RAISE EXCEPTION 'backup_app password from the slot is too short';
  END IF;
  BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'backup_app') THEN
      EXECUTE format('CREATE ROLE backup_app LOGIN PASSWORD %L', pw);
    ELSE
      EXECUTE format('ALTER ROLE backup_app WITH LOGIN PASSWORD %L', pw);
    END IF;
  EXCEPTION WHEN OTHERS THEN
    RAISE EXCEPTION 'backup_app login provisioning failed (SQLSTATE %)', SQLSTATE;
  END;
END
$do$;
GRANT pg_read_all_data TO backup_app;
SELECT 'backup_app login provisioned' AS status, rolcanlogin, rolsuper, rolcreaterole, rolbypassrls
  FROM pg_roles WHERE rolname = 'backup_app';
