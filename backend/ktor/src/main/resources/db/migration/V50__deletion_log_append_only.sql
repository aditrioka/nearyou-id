-- V50: deletion_log is append-only for the runtime role (#534, account-hard-delete-worker).
--
-- deletion_log (V27) records every executed account deletion. A restored backup replays it to delete
-- those accounts again, so the API must not be able to change or remove an entry. The spec said so
-- from the start, but V47's loop granted main_app UPDATE and DELETE on every table it did not name.
-- The only runtime writer is the hard-delete worker's INSERT.
--
-- TRUNCATE was never granted; it is named so that the statement says the whole rule. The owner (the
-- migrator) keeps its rights. Grants only: no data is touched, and an older image runs unchanged.
REVOKE UPDATE, DELETE, TRUNCATE ON deletion_log FROM main_app;
