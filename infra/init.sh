set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set=app_password="$DOCKET_PASSWORD" <<'SQL'
CREATE ROLE docket_app LOGIN PASSWORD :'app_password';
SQL
