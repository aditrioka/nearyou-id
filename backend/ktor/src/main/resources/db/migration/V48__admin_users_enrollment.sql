-- V48: single-use enrollment links for admin accounts created in the panel
-- (admin-account-management, STG-26).
--
-- An owner creates an admin from /admin/admin-accounts. The row starts with an
-- unknowable placeholder password_hash and totp_secret_encrypted = NULL (so the
-- login flow's totp_secret_missing path keeps it out), plus a one-time link
-- /admin/enroll/<token>. Only the token's SHA-256 (lowercase hex) is stored here;
-- the token itself is shown once to the owner and never persisted. The new admin
-- sets their own password + TOTP through the link; completion NULLs both columns.
-- Re-issue overwrites them (the old link dies); deactivation NULLs them.
--
-- Columns on admin_users rather than a new table: the admin_app role already holds
-- table-level SELECT/INSERT/UPDATE on admin_users (dev/scripts/admin-app-grants.sql),
-- so no grant change or staging re-provision is needed.
--
-- Idempotent (staging branch deploys may re-apply): IF NOT EXISTS on the columns and
-- the index, a catalog check around the CHECK constraint. Additive only: no existing
-- column changes, every existing row (including the V18 system actor) gets NULL/NULL,
-- which satisfies the pair CHECK. The partial index predicate has no NOW().

ALTER TABLE admin_users
    ADD COLUMN IF NOT EXISTS enrollment_token_hash TEXT,
    ADD COLUMN IF NOT EXISTS enrollment_expires_at TIMESTAMPTZ;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'admin_users_enrollment_pair_check'
           AND conrelid = 'public.admin_users'::regclass
    ) THEN
        ALTER TABLE admin_users
            ADD CONSTRAINT admin_users_enrollment_pair_check
            CHECK ((enrollment_token_hash IS NULL) = (enrollment_expires_at IS NULL));
    END IF;
END
$$;

CREATE UNIQUE INDEX IF NOT EXISTS admin_users_enrollment_token_idx
    ON admin_users (enrollment_token_hash)
    WHERE enrollment_token_hash IS NOT NULL;

COMMENT ON COLUMN admin_users.enrollment_token_hash IS
    'SHA-256 (lowercase hex) of the single-use enrollment token; the token itself is never stored. NULL once enrolled, deactivated, or never issued.';
COMMENT ON COLUMN admin_users.enrollment_expires_at IS
    'Expiry of the pending enrollment link (24 h from issue). NULL exactly when enrollment_token_hash is NULL.';
