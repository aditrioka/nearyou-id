-- RunMigrationsTest probe (scratch database only); idempotent so a repaired FAILED run can re-apply it.
ALTER TABLE runmigrations_probe ADD COLUMN IF NOT EXISTS note TEXT;
