-- RunMigrationsTest: a migration whose SQL fails (the column does not exist).
SELECT no_such_column FROM runmigrations_probe;
