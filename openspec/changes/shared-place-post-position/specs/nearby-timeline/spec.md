## MODIFIED Requirements

### Requirement: The Nearby query has a time limit

The database driver SHALL stop the Nearby query after 5 seconds. The limit SHALL be set on the statement, not on the connection or the pool.

- A stopped query SHALL give the normal server error: HTTP 500 with `error.code = "internal_error"`.
- Neither that response nor the error log SHALL contain the caller's position.
- The limit SHALL stay below the database's log threshold for slow statements, because such a log entry carries the bound values and the caller's position is not stored (`docs/06-Security-Privacy.md` § Retention Policy). `docs/07-Operations.md` § Log settings for the Nearby request position lists the settings to compare in each environment.

#### Scenario: A query that reaches the limit
- **GIVEN** a table lock that keeps the Nearby query waiting
- **WHEN** a viewer requests Nearby
- **THEN** the response is HTTP 500 with the normal `internal_error` body once the limit is reached AND neither the response nor the logged error contains the position

#### Scenario: The endpoint works again afterwards
- **GIVEN** a Nearby query was stopped by the limit and the lock is gone
- **WHEN** the same viewer requests Nearby again
- **THEN** the response is HTTP 200
