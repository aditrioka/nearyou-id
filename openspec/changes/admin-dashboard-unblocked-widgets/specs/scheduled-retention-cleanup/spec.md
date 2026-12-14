## ADDED Requirements

### Requirement: Each run records the day's database size

Each worker run SHALL upsert one `db_size_snapshots` row for the current UTC date, holding `pg_database_size(current_database())`, so that the admin dashboard can show a database-size growth trend. The step SHALL run after the database sweeps and before the export-archive removal. A second run on the same UTC date SHALL overwrite that date's reading, so the table holds at most one row per date.

The step SHALL be fail-soft: if it fails, the worker SHALL emit one WARN log line with `event=db_size_snapshot_failed` and the error class, and SHALL continue the run. The response body and the `retention_cleanup` INFO log line SHALL NOT change.

#### Scenario: A run records today's size and a same-day re-run keeps one row

- **WHEN** the worker runs twice on the same UTC date
- **THEN** exactly one `db_size_snapshots` row SHALL exist for that date
- **AND** its `size_bytes` SHALL be greater than 0

#### Scenario: A failed snapshot does not fail the run

- **GIVEN** the snapshot step throws
- **WHEN** the worker runs with an expired export archive pending
- **THEN** the run SHALL complete
- **AND** the export-archive removal SHALL still run, leaving that export `expired`

#### Scenario: The snapshot runs between the database sweeps and the export removal

- **WHEN** the worker runs
- **THEN** the snapshot step SHALL run after the post-edit sweep and before the export archives are listed
