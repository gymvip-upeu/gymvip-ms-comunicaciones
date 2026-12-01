#!/usr/bin/env bash
# CI-only recovery rehearsal. No production endpoints, credentials or dumps.
set -euo pipefail

if [[ "${CI:-}" != "true" || "${GITHUB_ACTIONS:-}" != "true" ||
      ! "${POSTGRES_CONTAINER:-}" =~ ^[a-f0-9]{12,64}$ ]]; then
  echo 'Recovery rehearsal requires the isolated GitHub PostgreSQL service container.' >&2
  exit 2
fi

container="$POSTGRES_CONTAINER"
archive='/tmp/gymvip-comms-ci-restore.dump'
psql_ci() { docker exec "$container" psql --no-psqlrc -U comms_ci -d "$1" -v ON_ERROR_STOP=1 -Atc "$2"; }
cleanup() { docker exec "$container" rm -f "$archive" >/dev/null 2>&1 || true; }
trap cleanup EXIT
trap 'echo "Recovery rehearsal failed at line $LINENO; no production database was accessed." >&2' ERR

[[ "$(psql_ci comms_ci 'select current_database()')" == 'comms_ci' ]]
# Flyway may also record a successful SCHEMA marker without a version.
# Count versioned migrations, matching PostgresMigrationContractTest.
[[ "$(psql_ci comms_ci 'select count(*) from comms_ci.flyway_schema_history_comms where success and version is not null')" == '4' ]]

# A committed fixture makes an empty or wrong-schema restore fail visibly.
docker exec -i "$container" psql --no-psqlrc -U comms_ci -d comms_ci -v ON_ERROR_STOP=1 >/dev/null <<'SQL'
create table comms_ci.v4_restore_probe (id integer primary key, marker text not null);
insert into comms_ci.v4_restore_probe values (1, 'synthetic-restore-only');
SQL
before_count="$(psql_ci comms_ci 'select count(*) from comms_ci.communication_attempts')"
digest_sql="select md5(coalesce(string_agg(row_to_json(a)::text, E'\n' order by id), '')) from comms_ci.communication_attempts a"
before_digest="$(psql_ci comms_ci "$digest_sql")"

docker exec "$container" pg_dump -U comms_ci -d comms_ci --schema=comms_ci \
  --format=custom --no-owner --no-acl --file="$archive"
# Never drop or overwrite a database; a pre-existing destination is an error.
docker exec "$container" createdb -U comms_ci comms_restore_ci
SECONDS=0
docker exec "$container" pg_restore -U comms_ci -d comms_restore_ci --no-owner --no-acl \
  --single-transaction --exit-on-error "$archive"
restore_seconds="$SECONDS"

[[ "$(psql_ci comms_restore_ci 'select marker from comms_ci.v4_restore_probe where id=1')" == 'synthetic-restore-only' ]]
[[ "$(psql_ci comms_restore_ci 'select count(*) from comms_ci.flyway_schema_history_comms where success and version is not null')" == '4' ]]
[[ "$(psql_ci comms_restore_ci 'select count(*) from comms_ci.communication_attempts')" == "$before_count" ]]
[[ "$(psql_ci comms_restore_ci "$digest_sql")" == "$before_digest" ]]

mkdir -p target
printf '{"state":"APROBADO","scope":"synthetic PostgreSQL communications schema","migrations":4,"restoredRows":%s,"restoreSeconds":%s,"productionRestore":false,"providerBackupVerified":false}\n' \
  "$before_count" "$restore_seconds" > target/restore-verification.json
echo 'Synthetic PostgreSQL recovery verified: migrations, committed probe and communication row digest match.'
