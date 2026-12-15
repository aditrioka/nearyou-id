-- V49: db_size_snapshots — one database-size reading per UTC day, for the admin
-- Operational Dashboard's DB-size trend (`admin-dashboard-unblocked-widgets`, #303;
-- docs/07 § Operational Dashboard "DB size trend").
--
-- Writer: the daily retention worker (`POST /internal/cleanup`, scheduled-retention-
-- cleanup) upserts today's row with pg_database_size(current_database()) on the main
-- pool, as main_app: V47's default privileges give it DML on this table, as on every
-- table a later migration creates. A second run on the same day overwrites that day's
-- reading, so the table holds at most one row per day.
-- Reader: the admin dashboard, over the admin_app pool. The SELECT grant lives in
-- dev/scripts/admin-app-grants.sql (operational, not Flyway, per the V16 admin
-- design D4); until it is applied the dashboard omits the trend row and nothing else.
--
-- No retention sweep: one row per day is about 365 rows a year and holds no personal
-- data. No API-role grant: V44's default privileges give anon/authenticated nothing.
CREATE TABLE db_size_snapshots (
    snapshot_date DATE PRIMARY KEY,
    size_bytes    BIGINT NOT NULL
);
