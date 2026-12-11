## ADDED Requirements

### Requirement: `admin_actions_log` is append-only for every database role

Migration `V43__admin_actions_log_immutable.sql` SHALL install on `admin_actions_log`:

- a `BEFORE UPDATE OR DELETE … FOR EACH ROW` trigger named `admin_actions_log_immutable`;
- a `BEFORE TRUNCATE … FOR EACH STATEMENT` trigger named `admin_actions_log_no_truncate`.

Both SHALL execute a function that raises an exception (SQLSTATE `P0001`) whose message contains `admin_actions_log is append-only`. The guard SHALL NOT depend on the connecting role: it binds the table owner (the main API role), `admin_app`, and any future role. INSERT SHALL remain unaffected.

The migration SHALL contain no `GRANT` or `REVOKE` (role grants stay operational), and SHALL be idempotent (`CREATE OR REPLACE FUNCTION`, `DROP TRIGGER IF EXISTS` before each `CREATE TRIGGER`), so a staging branch deploy can re-apply it.

The only sanctioned bypasses SHALL be:

- the table owner's `ALTER TABLE admin_actions_log DISABLE TRIGGER …`, in a reviewed one-off (e.g. an approved retention purge), never from application code;
- on the local/CI test database only, a superuser session's `SET session_replication_role = replica`, scoped to a test-cleanup block and restored before the connection is reused.

No application role SHALL be able to use either bypass.

#### Scenario: UPDATE of an audit row is rejected for the table owner
- **GIVEN** an `admin_actions_log` row
- **WHEN** the table-owner role (the main API role) runs `UPDATE admin_actions_log SET reason = … WHERE id = <row>`
- **THEN** the statement SHALL fail with SQLSTATE `P0001` and a message containing `admin_actions_log is append-only`
- **AND** the row SHALL be unchanged

#### Scenario: DELETE of an audit row is rejected for the table owner
- **GIVEN** an `admin_actions_log` row
- **WHEN** the table-owner role runs `DELETE FROM admin_actions_log WHERE id = <row>`
- **THEN** the statement SHALL fail with SQLSTATE `P0001` AND the row SHALL still exist

#### Scenario: TRUNCATE is rejected
- **WHEN** the table-owner role runs `TRUNCATE admin_actions_log`
- **THEN** the statement SHALL fail with SQLSTATE `P0001`

#### Scenario: INSERT still works
- **WHEN** any role with INSERT privilege inserts a well-formed `admin_actions_log` row
- **THEN** the insert SHALL succeed

#### Scenario: Re-applying V43 is clean
- **GIVEN** V43 already applied
- **WHEN** the V43 file is executed again
- **THEN** it SHALL complete without error AND exactly the two triggers SHALL exist on `admin_actions_log`, enabled, and still reject UPDATE/DELETE/TRUNCATE

#### Scenario: The test-cleanup bypass is session-scoped
- **GIVEN** a superuser connection on the test database
- **WHEN** a DELETE on `admin_actions_log` runs inside the `session_replication_role = replica` cleanup block
- **THEN** the DELETE SHALL succeed
- **AND** after the block, a DELETE on the same connection SHALL again fail with SQLSTATE `P0001`
