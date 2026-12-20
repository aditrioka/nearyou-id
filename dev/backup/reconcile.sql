-- Re-apply account deletions to a restored database (#534, docs/04 § Post-restore reconciliation).
--
-- A dump taken before an account was hard-deleted still holds that person's data. This replays what
-- AccountHardDeleteWorker did, for every entry of the off-site deletion log whose user is live again
-- in the restored data. It must leave the same state as the worker: BackupReconcileParityTest runs
-- both and compares, so a table added to the worker's cascade has to be added here too.
--
-- Input: temp table restored_deletion_log (id uuid, user_id uuid, executed_at timestamptz, source text,
-- private boolean), loaded by restore-reconcile.sh. Run inside one transaction, before anything serves traffic.
-- Safe to re-run: an account that is already tombstoned is skipped.

-- The log says whether the account was private when it was deleted; the restored row may be older than that.
-- An entry without the value counts as private.
CREATE TEMP TABLE resurrected AS
SELECT u.id, min(l.executed_at) AS executed_at, bool_or(coalesce(l.private, TRUE)) AS private
  FROM restored_deletion_log l
  JOIN users u ON u.id = l.user_id
 WHERE u.deleted_at IS NULL
 GROUP BY u.id;

UPDATE users u SET
    deleted_at              = r.executed_at,
    display_name            = 'Akun Dihapus',
    bio                     = NULL,
    email                   = NULL,
    google_id_hash          = NULL,
    apple_id_hash           = NULL,
    device_fingerprint_hash = NULL,
    date_of_birth           = DATE '1900-01-01',
    apple_relay_email       = FALSE,
    invite_code_prefix      = '0' || left(gen_random_uuid()::text, 7),
    username                = 'deleted_user_' || left(u.id::text, 8),
    private_profile_opt_in  = r.private,
    privacy_flip_scheduled_at = NULL
  FROM resurrected r
 WHERE u.id = r.id;

UPDATE chat_messages m
   SET embedded_post_snapshot = m.embedded_post_snapshot
       || jsonb_build_object('authorUsername', u.username, 'authorDisplayName', u.display_name)
  FROM resurrected r
  JOIN users u ON u.id = r.id
 WHERE m.embedded_post_author_id = r.id
   AND m.embedded_post_snapshot IS NOT NULL;

DELETE FROM refresh_tokens  WHERE user_id IN (SELECT id FROM resurrected);
DELETE FROM follows         WHERE follower_id IN (SELECT id FROM resurrected) OR followee_id IN (SELECT id FROM resurrected);
DELETE FROM user_blocks     WHERE blocker_id IN (SELECT id FROM resurrected) OR blocked_id IN (SELECT id FROM resurrected);
DELETE FROM user_fcm_tokens WHERE user_id IN (SELECT id FROM resurrected);
DELETE FROM notifications   WHERE user_id IN (SELECT id FROM resurrected);
DELETE FROM login_events    WHERE user_id IN (SELECT id FROM resurrected);

UPDATE deletion_requests d
   SET executed_at = r.executed_at
  FROM resurrected r
 WHERE d.user_id = r.id AND d.executed_at IS NULL AND d.cancelled_at IS NULL;

-- Requests still in their grace period start it again. The dump cannot know who cancelled afterwards,
-- and the worker would delete that person for good on its first run. Apple's account-deleted events
-- have no grace period and stay due.
UPDATE deletion_requests
   SET scheduled_hard_delete_at = GREATEST(scheduled_hard_delete_at, now() + INTERVAL '30 days')
 WHERE executed_at IS NULL AND cancelled_at IS NULL AND source <> 'apple_s2s_account_delete';

-- A private profile stays private until that new date (PrivacyWindow.kt). A window that looks over moves too:
-- the dump cannot tell whether the profile had become public, and private is the safe side.
UPDATE users u
   SET privacy_flip_scheduled_at = d.latest + INTERVAL '30 days'
  FROM (SELECT user_id, max(scheduled_hard_delete_at) AS latest
          FROM deletion_requests
         WHERE executed_at IS NULL AND cancelled_at IS NULL
         GROUP BY user_id) d
 WHERE u.id = d.user_id AND u.deleted_at IS NULL AND u.privacy_flip_scheduled_at IS NOT NULL;

INSERT INTO deletion_log (id, user_id, executed_at, source)
SELECT id, user_id, executed_at, source FROM restored_deletion_log
ON CONFLICT (id) DO NOTHING;

-- The system actor (the one the scheduled workers use): no human admin did this.
INSERT INTO admin_actions_log (admin_id, action_type, target_type, reason, after_state)
SELECT '54b53072-540e-3eb8-b8e9-343e71f28176'::uuid, 'restore_reconciliation', 'database', 'backup restore: deletion log re-applied',
       jsonb_build_object('log_entries', (SELECT count(*) FROM restored_deletion_log),
                          'retombstoned', (SELECT count(*) FROM resurrected));

-- The gate: no account in the log may be live. A failure aborts the transaction and the restore.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM users u JOIN restored_deletion_log l ON l.user_id = u.id WHERE u.deleted_at IS NULL) THEN
        RAISE EXCEPTION 'reconciliation left a deleted account live';
    END IF;
END $$;
