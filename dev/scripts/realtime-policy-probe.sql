-- Realtime private-channel authorization probe (V45, #661). Read-only: one transaction, rolled back,
-- no rows written. Runs on staging / production and in the CI supabase-parity lane.
--
--   psql "<connection>" -X -v ON_ERROR_STOP=1 \
--        -v sub=<user uuid> -v conversation=<conversation uuid> -f dev/scripts/realtime-policy-probe.sql
--
-- It sets what Supabase Realtime sets for a join of the private channel `conversation:<conversation>`
-- (the token's claims and the topic), switches to `authenticated`, and evaluates the installed
-- participants_can_subscribe policy two ways:
--   * visible_rows: the SELECT on realtime.messages a join runs. Before V45 it fails with 42501
--     (permission denied for table conversation_participants), whatever the ids.
--   * allowed: the policy's own expression, read from pg_policy, which is the join decision. True only
--     when `sub` is an active participant of `conversation`. (visible_rows is 0 here either way: the
--     probe writes no message row.)
--   * select_policies: Realtime ORs every SELECT policy on realtime.messages into the decision, so
--     anything other than 1 means `allowed` is not the whole answer.
-- Both ids are cast to uuid up front: a typo fails loudly instead of reading as a deny.
BEGIN;

SELECT set_config('request.jwt.claims', json_build_object('sub', :'sub'::uuid, 'role', 'authenticated')::text, true),
       set_config('realtime.topic', 'conversation:' || :'conversation'::uuid, true);

SELECT count(*) AS select_policies
  FROM pg_policy
 WHERE polrelid = 'realtime.messages'::regclass AND polcmd IN ('r', '*');

SELECT format('SELECT (%s) AS allowed', pg_get_expr(polqual, polrelid)) AS decision
  FROM pg_policy
 WHERE polrelid = 'realtime.messages'::regclass AND polname = 'participants_can_subscribe'
\gset

SET LOCAL ROLE authenticated;

SELECT count(*) AS visible_rows FROM realtime.messages WHERE topic = current_setting('realtime.topic');

:decision;

ROLLBACK;
