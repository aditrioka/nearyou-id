-- admin_app privileges: the single source for both
--   * dev/scripts/provision-admin-app-staging.sh (staging/prod provisioning), and
--   * the backend test harness (AdminAppRole, backend test sources), which runs every
--     `withAdminApp` admin route suite through an `admin_app` connection — so a
--     table the admin code touches without a grant here fails the suite.
-- Assumes the `admin_app` role exists. Idempotent: GRANT/REVOKE converge on re-run.
-- Enumerated per table, never `ON ALL TABLES`; no ALTER DEFAULT PRIVILEGES; no
-- BYPASSRLS. A new table the admin module touches needs its line here.
-- No function grants: every app function in public is a trigger function. Since V44 (#547)
-- PUBLIC cannot execute functions the migrator creates, so a non-trigger function the admin
-- code calls needs a GRANT EXECUTE line here (docs/05 § Supabase API Roles).
-- No tilde character anywhere in this file: the provisioning script passes it
-- through gcloud --set-env-vars with the tilde as the delimiter.

-- Schema usage.
GRANT USAGE ON SCHEMA public TO admin_app;

-- Identity + auth.
GRANT SELECT, INSERT, UPDATE, DELETE ON users TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON refresh_tokens TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON reserved_usernames TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON rejected_identifiers TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON username_history TO admin_app;

-- Social graph + posts.
GRANT SELECT, INSERT, UPDATE, DELETE ON posts TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON post_likes TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON post_replies TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON follows TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON user_blocks TO admin_app;
-- Post edit history viewer (admin-post-edit-history): read-only.
GRANT SELECT ON post_edits TO admin_app;

-- Chat.
GRANT SELECT, INSERT, UPDATE, DELETE ON conversations TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON conversation_participants TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON chat_messages TO admin_app;

-- Moderation queue + reports.
GRANT SELECT, INSERT, UPDATE, DELETE ON reports TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON moderation_queue TO admin_app;
-- Username oversight accept side upserts a one-shot approval; never deletes
-- (the live PATCH gate consumes it via UPDATE on the main API role).
GRANT SELECT, INSERT, UPDATE ON username_flag_overrides TO admin_app;
-- Appeal review approve/reject/supersede.
GRANT SELECT, UPDATE ON appeals TO admin_app;
-- CSAM log: the only admin_app access is the Kominfo-report stamp (the conditional
-- UPDATE in the filing transaction). List/detail/decrypt reads go through the
-- main-pool CsamRepository, so admin_app gets no other column of this evidence table.
-- REVOKE ALL first so a re-run converges from any earlier table-level grant.
REVOKE ALL ON csam_detection_archive FROM admin_app;
GRANT SELECT (id, kominfo_reported_at) ON csam_detection_archive TO admin_app;
GRANT UPDATE (kominfo_report_id, kominfo_reported_at) ON csam_detection_archive TO admin_app;

-- Account lifecycle queues.
GRANT SELECT, UPDATE ON deletion_requests TO admin_app;
GRANT SELECT, UPDATE ON data_export_requests TO admin_app;

-- Premium / referral read context (grace monitor, referral manual grant).
GRANT SELECT ON subscription_events TO admin_app;
GRANT SELECT ON granted_entitlements TO admin_app;

-- Notifications + push.
GRANT SELECT, INSERT, UPDATE, DELETE ON notifications TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON user_fcm_tokens TO admin_app;

-- Admin self-management (the V16 admin schema).
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_users TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_webauthn_credentials TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_sessions TO admin_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON admin_webauthn_challenges TO admin_app;

-- admin_actions_log: SELECT + INSERT only (append-only).
GRANT SELECT, INSERT ON admin_actions_log TO admin_app;

-- Reference data: SELECT only (admin_regions is DDL-managed via V11/V12).
GRANT SELECT ON admin_regions TO admin_app;

-- Dashboard DB-size trend (db_size_snapshots): SELECT only; the retention worker writes it on the main pool.
GRANT SELECT ON db_size_snapshots TO admin_app;

-- Views: SELECT only (shadow-ban-aware reads).
GRANT SELECT ON visible_posts TO admin_app;
GRANT SELECT ON visible_users TO admin_app;

-- Immutability, role layer. Belt-and-braces with the grants above (which never
-- give UPDATE/DELETE/TRUNCATE on the log) and with the V43 trigger (which binds
-- every role): this catches drift if a later edit widens the log's grant.
REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app;
