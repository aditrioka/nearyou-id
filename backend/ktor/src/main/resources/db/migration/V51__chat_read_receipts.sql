-- V51: chat read receipts (the `chat-read-receipts` capability, STG-9 / #590).
--
-- users.read_receipts_enabled is the one Settings switch, on by default. It works both ways: whoever
-- turns it off neither sends receipts nor sees them.
--
-- conversation_participants.receipt_read_at is the reader's read cursor as shared with the other
-- participant. Mark-read moves it with last_read_at, but only while the reader's switch is on and no
-- block exists in either direction. Receipts are computed from this column only, never from
-- last_read_at, so reads made while the switch was off, during a block, or before this migration never
-- show. Nothing is backfilled: every existing row starts NULL, so no message read before V51 shows a tick.
--
-- visible_users is re-created to carry the switch (the receipt read checks the partner's switch through
-- the view). Its column list is written out instead of V25's `SELECT u.*`: `*` would now also append
-- V42's users.banned_at and users.ban_origin, which V42 deliberately kept out of the view. The list is
-- the view's 24 columns as of V50, in order, plus read_receipts_enabled at the end. The next column the
-- view needs must be appended the same way. If a database's view has a different list, CREATE OR REPLACE
-- fails and the migration rolls back; it never produces a different view. main_app keeps its SELECT
-- grant across CREATE OR REPLACE VIEW.
--
-- read_receipts_enabled is not an allowlisted privacy flag (openspec/project.md lists only
-- private_profile_opt_in), like hide_distance_opt_in.
--
-- Re-applying the file changes nothing: the column adds use IF NOT EXISTS and the view is the same.

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE conversation_participants
    ADD COLUMN IF NOT EXISTS receipt_read_at TIMESTAMPTZ;

CREATE OR REPLACE VIEW visible_users AS
    SELECT u.id,
           u.username,
           u.display_name,
           u.bio,
           u.email,
           u.google_id_hash,
           u.apple_id_hash,
           u.apple_relay_email,
           u.date_of_birth,
           u.private_profile_opt_in,
           u.privacy_flip_scheduled_at,
           u.is_shadow_banned,
           u.is_banned,
           u.suspended_until,
           u.device_fingerprint_hash,
           u.token_version,
           u.username_last_changed_at,
           u.invite_code_prefix,
           u.analytics_consent,
           u.subscription_status,
           u.inviter_reward_claimed_at,
           u.created_at,
           u.deleted_at,
           u.hide_distance_opt_in,
           u.read_receipts_enabled
    FROM users u
    WHERE u.deleted_at IS NULL
      AND u.is_shadow_banned = FALSE;
