#!/bin/bash
set -e
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<-EOSQL
  CREATE ROLE migrator LOGIN PASSWORD '${MIGRATOR_PASSWORD}';
  CREATE ROLE app_user LOGIN PASSWORD '${APP_PASSWORD}';

  GRANT CONNECT ON DATABASE ${POSTGRES_DB} TO migrator, app_user;
  ALTER SCHEMA public OWNER TO migrator;
  -- Creating it needs CREATE on the database, which migrator shouldn't have
  CREATE EXTENSION IF NOT EXISTS unaccent;
  GRANT USAGE ON SCHEMA public TO app_user;

  ALTER DEFAULT PRIVILEGES FOR ROLE migrator IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO app_user;
EOSQL
