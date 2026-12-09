-- V42: record the live moderation action on `users`; add the `superseded` appeal status.
--
-- Backs `appeal-eligibility-edge-cases` (issue #632, STG-41). Before V42 nothing on
-- `users` said WHICH moderation action is live (only `is_banned` / `suspended_until`),
-- so an appeal approval could lift an action it was not filed against (a suspension
-- appeal lifting a later permanent ban), and the own-status read could not tell an old
-- same-type decision from one on the live action.
--
--   users.banned_at   start of the live action. Set to NOW() by every write that starts
--                     one: admin / report-queue suspend, admin / report-queue permanent
--                     ban, and the CSAM takedown. Never cleared on unban (it is read only
--                     while is_banned); NULL = start unknown (banned before V42, or seeded
--                     directly) and every reader treats NULL as "not provably newer".
--   users.ban_origin  'admin' | 'csam', set by the same writes. Gates who may lift the
--                     ban: a CSAM-origin ban is owner-only to lift (appeal approve and
--                     manual unban).
--
-- No CHECK couples is_banned to these columns: pre-V42 banned rows have no reliable
-- start time, and test/smoke fixtures seed is_banned directly. Not added to the
-- `visible_users` view (moderation state stays off the user-visibility view; nothing
-- reads it there).
--
-- `appeals.status` gains 'superseded': an appeal closed because a newer moderation
-- action started (not a reviewer decision, so no appeal_decided notification). The V34
-- CHECK is inline, auto-named `appeals_status_check`; it is dropped + re-added in ONE
-- ALTER (the V40 `notifications_type_check` precedent). Plain DROP, not IF EXISTS, so a
-- differently-named constraint fails this migration loudly instead of keeping the old
-- 3-value set. The partial indexes filter on the constant 'pending' and are unchanged.
--
-- Re-appliable (a staging branch deploy may re-run it after a Flyway repair): the column
-- adds are IF NOT EXISTS, the CHECK swap re-creates the same 4-value set, and both
-- UPDATEs converge (re-running them changes nothing a first run did not).

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS banned_at  TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS ban_origin TEXT CONSTRAINT users_ban_origin_check CHECK (ban_origin IN ('admin', 'csam'));

ALTER TABLE appeals
    DROP CONSTRAINT appeals_status_check,
    ADD CONSTRAINT appeals_status_check CHECK (status IN ('pending', 'approved', 'rejected', 'superseded'));

-- Backfill the origin of live CSAM bans from the csam_takedown audit trail (target_type
-- 'user', target_id = the uploader). The safe direction: it can only make a lift
-- stricter (owner-only). It also clears suspended_until: before V42 the takedown skipped
-- an already-suspended uploader, so their CSAM match left a 7-day suspension the unban
-- worker would lift. This converges them on what the fixed takedown does (escalate to a
-- permanent ban); the supersede below then closes their pending suspension appeal.
-- banned_at is deliberately NOT backfilled (no reliable source).
UPDATE users u
   SET ban_origin = 'csam', suspended_until = NULL
 WHERE u.is_banned = TRUE
   AND EXISTS (
       SELECT 1
         FROM admin_actions_log l
        WHERE l.action_type = 'csam_takedown'
          AND l.target_type = 'user'
          AND l.target_id = u.id::text
   );

-- One-time cleanup of the escalation bug this change fixes: a pending appeal whose
-- action_type no longer matches its banned subject's live action was filed against an
-- earlier action. Supersede it so approving it can never lift the live one, and so the
-- subject can appeal the live action.
UPDATE appeals a
   SET status = 'superseded', reviewed_at = NOW()
  FROM users u
 WHERE a.user_id = u.id
   AND a.status = 'pending'
   AND u.is_banned = TRUE
   AND a.action_type <> CASE WHEN u.suspended_until IS NULL THEN 'permanent_ban' ELSE 'suspension' END;
