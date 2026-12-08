#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/docker-compose.yml"
PROJECT_NAME=""
TARGET_VOLUME="${POSTGRES_DATA_VOLUME:-openjcockpit-postgres19-data}"
TARGET_IMAGE="${POSTGRES_UPGRADE_IMAGE:-postgres:19-alpine@sha256:cac45fb483caee3668946088a1c0532db89d5285c28dbfeac889b4068296e06f}"
SOURCE_IMAGE="${POSTGRES_SOURCE_IMAGE:-postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71}"
BACKUP_DIR="${HOME:?HOME must be set}/.openjcockpit/postgres-upgrades"
AUTO_CONFIRM=0
SOURCE_PROJECT=""
SOURCE_VOLUME=""
SOURCE_SERVICE_CONTAINER=""
SOURCE_CONTAINER=""
TARGET_CONTAINER=""
TARGET_ENV_FILE=""
APPS_STOPPED=0
CUTOVER=0
APP_SERVICES=()

usage() {
  cat <<'EOF'
Usage: scripts/upgrade-local-postgres-18-to-19.sh [options]

Manual recovery only: run this when the local PostgreSQL 18 container fails to
start after updating the Docker Compose configuration to PostgreSQL 19. It
logically migrates the existing PostgreSQL 18 data volume (discovered from
docker inspect) into a fresh PostgreSQL 19 volume. The source volume is
retained. Do not use this script unless PostgreSQL 18 was previously used.

Options:
  --compose-file FILE   Compose file to use (default: docker-compose.yml)
  --project-name NAME   Compose project name (normally inferred from the directory)
  --target-volume NAME  Fresh target volume (default: openjcockpit-postgres19-data)
  --backup-dir DIR      Secure directory for the SQL backup and migration record
  --yes                 Skip the interactive confirmation
  -h, --help            Show this help

POSTGRES_UPGRADE_IMAGE can override the pinned PostgreSQL 19 target image.
POSTGRES_SOURCE_IMAGE can override the pinned PostgreSQL 18 source image.
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --compose-file)
      [ "$#" -ge 2 ] || { echo "upgrade: --compose-file requires a path" >&2; exit 2; }
      COMPOSE_FILE="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"
      shift 2
      ;;
    --project-name)
      [ "$#" -ge 2 ] || { echo "upgrade: --project-name requires a name" >&2; exit 2; }
      PROJECT_NAME="$2"
      shift 2
      ;;
    --target-volume)
      [ "$#" -ge 2 ] || { echo "upgrade: --target-volume requires a name" >&2; exit 2; }
      TARGET_VOLUME="$2"
      shift 2
      ;;
    --backup-dir)
      [ "$#" -ge 2 ] || { echo "upgrade: --backup-dir requires a path" >&2; exit 2; }
      BACKUP_DIR="$2"
      shift 2
      ;;
    --yes) AUTO_CONFIRM=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "upgrade: unknown option: $1" >&2; usage >&2; exit 2 ;;
  esac
done

[ -f "$COMPOSE_FILE" ] || { echo "upgrade: Compose file not found: $COMPOSE_FILE" >&2; exit 1; }
command -v docker >/dev/null 2>&1 || { echo "upgrade: Docker is required" >&2; exit 1; }
docker info >/dev/null 2>&1 || { echo "upgrade: Docker daemon is unavailable" >&2; exit 1; }
docker image inspect "$SOURCE_IMAGE" >/dev/null 2>&1 || {
  echo "upgrade: PostgreSQL 18 Docker image is required but not present locally: $SOURCE_IMAGE" >&2
  echo "upgrade: pull or load the PostgreSQL 18 image before running this manual recovery" >&2
  exit 1
}

COMPOSE=(docker compose --project-directory "$(dirname "$COMPOSE_FILE")" -f "$COMPOSE_FILE")
if [ -n "$PROJECT_NAME" ]; then
  COMPOSE+=(--project-name "$PROJECT_NAME")
fi
compose() { "${COMPOSE[@]}" "$@"; }
source_query() { docker exec "$SOURCE_CONTAINER" psql -X -qAt -U keycloak -d "$1" -c "$2"; }
target_query() {
  PGPASSWORD="$UPGRADE_PASSWORD" docker exec -e PGPASSWORD "$TARGET_CONTAINER" \
    psql -X -qAt -U "$UPGRADE_USER" -d "$1" -c "$2"
}

SOURCE_SERVICE_CONTAINER="$(compose ps --all --quiet postgres | head -n 1)"
[ -n "$SOURCE_SERVICE_CONTAINER" ] || {
  echo "upgrade: could not find the Compose 'postgres' container; docker inspect is required to locate the PostgreSQL 18 data volume" >&2
  echo "upgrade: this script is manual recovery for a failed PostgreSQL 18 startup after a Compose update; wrong state" >&2
  exit 1
}

# PostgreSQL 18+ stores PGDATA under /var/lib/postgresql/<major>/docker.
# The volume mounted at this parent is the persistent cluster, not a nested /data mount.
DATA_VOLUME="$(docker inspect --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql"}}{{.Name}}{{end}}{{end}}' "$SOURCE_SERVICE_CONTAINER")"
LEGACY_DATA_VOLUME="$(docker inspect --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}' "$SOURCE_SERVICE_CONTAINER")"
if [ -n "$DATA_VOLUME" ]; then
  SOURCE_VOLUME="$DATA_VOLUME"
elif [ -n "$LEGACY_DATA_VOLUME" ]; then
  SOURCE_VOLUME="$LEGACY_DATA_VOLUME"
else
  echo "upgrade: could not determine the PostgreSQL data volume from docker inspect of container '$SOURCE_SERVICE_CONTAINER'" >&2
  echo "upgrade: expected a Docker volume mounted at /var/lib/postgresql or /var/lib/postgresql/data; wrong state" >&2
  exit 1
fi

[ -n "$SOURCE_VOLUME" ] || { echo "upgrade: docker inspect did not provide a PostgreSQL data volume; wrong state" >&2; exit 1; }
[ "$SOURCE_VOLUME" != "$TARGET_VOLUME" ] || {
  echo "upgrade: source and target volumes must differ ($SOURCE_VOLUME)" >&2
  exit 1
}
SOURCE_PROJECT="$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}' "$SOURCE_SERVICE_CONTAINER")"
[ -n "$SOURCE_PROJECT" ] || { echo "upgrade: could not identify the source Compose project from docker inspect; wrong state" >&2; exit 1; }
docker volume inspect "$SOURCE_VOLUME" >/dev/null 2>&1 || {
  echo "upgrade: inspected PostgreSQL 18 source volume does not exist: $SOURCE_VOLUME" >&2
  exit 1
}
SOURCE_DATA_VERSION="$(
  docker run --rm --entrypoint /bin/sh -v "$SOURCE_VOLUME:/var/lib/postgresql:ro" "$SOURCE_IMAGE" \
    -c 'if [ ! -f /var/lib/postgresql/18/docker/PG_VERSION ]; then exit 2; fi; cat /var/lib/postgresql/18/docker/PG_VERSION' 2>/dev/null || true
)"
[ "$SOURCE_DATA_VERSION" = "18" ] || {
  echo "upgrade: volume '$SOURCE_VOLUME' does not contain a PostgreSQL 18 cluster at /var/lib/postgresql/18/docker" >&2
  echo "upgrade: refusing to initialize a blank cluster or risk migrating the wrong data; inspect every mount on the stopped postgres container" >&2
  exit 1
}
if docker volume inspect "$TARGET_VOLUME" >/dev/null 2>&1; then
  echo "upgrade: target volume already exists: $TARGET_VOLUME" >&2
  echo "upgrade: choose a new --target-volume; existing volumes are never overwritten" >&2
  exit 1
fi

if [ "$AUTO_CONFIRM" -ne 1 ]; then
  printf "This stops local services, opens volume '%s' with PostgreSQL 18 for backup, then switches Compose to PostgreSQL 19. The source volume is retained. Continue? [y/N] " "$SOURCE_VOLUME"
  IFS= read -r answer
  case "$answer" in
    y|Y|yes|YES) ;;
    *) echo "upgrade: aborted"; exit 1 ;;
  esac
fi

umask 077
mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
BACKUP_FILE="$BACKUP_DIR/postgres18-to-19-$STAMP-$$.sql"
BACKUP_TMP="$BACKUP_FILE.partial"
INFO_FILE="$BACKUP_DIR/postgres18-to-19-$STAMP-$$.txt"
COUNTS_SQL="$BACKUP_DIR/.table-counts-$$.sql"
UPGRADE_USER="ojc_upgrade_$$"
UPGRADE_PASSWORD="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
SOURCE_CONTAINER="openjcockpit-postgres18-source-$$"
TARGET_CONTAINER="openjcockpit-postgres19-upgrade-$$"
TARGET_ENV_FILE="$BACKUP_DIR/.postgres-upgrade-$$.env"

cat > "$COUNTS_SQL" <<'SQL'
CREATE TEMP TABLE table_counts(table_name text, row_count bigint);
DO $$
DECLARE
  item record;
  row_total bigint;
BEGIN
  FOR item IN
    SELECT schemaname, tablename
    FROM pg_tables
    WHERE schemaname <> 'information_schema' AND schemaname !~ '^pg_'
    ORDER BY schemaname, tablename
  LOOP
    EXECUTE format('SELECT count(*) FROM %I.%I', item.schemaname, item.tablename) INTO row_total;
    INSERT INTO table_counts VALUES (item.schemaname || '.' || item.tablename, row_total);
  END LOOP;
END
$$;
SELECT table_name || '|' || row_count FROM table_counts ORDER BY table_name;
SQL

cleanup() {
  status=$?
  rm -f "$COUNTS_SQL"
  rm -f "$TARGET_ENV_FILE"
  if [ "$status" -ne 0 ]; then
    rm -f "$BACKUP_TMP"
  fi
  if [ -n "$TARGET_CONTAINER" ]; then
    if docker inspect "$TARGET_CONTAINER" >/dev/null 2>&1; then
      docker stop --time 30 "$TARGET_CONTAINER" >/dev/null 2>&1 || docker rm -f "$TARGET_CONTAINER" >/dev/null 2>&1 || true
      docker rm "$TARGET_CONTAINER" >/dev/null 2>&1 || true
    fi
  fi
  if [ -n "$SOURCE_CONTAINER" ] && docker inspect "$SOURCE_CONTAINER" >/dev/null 2>&1; then
    docker stop --time 30 "$SOURCE_CONTAINER" >/dev/null 2>&1 || docker rm -f "$SOURCE_CONTAINER" >/dev/null 2>&1 || true
    docker rm "$SOURCE_CONTAINER" >/dev/null 2>&1 || true
  fi
  if [ "$status" -ne 0 ]; then
    echo "upgrade: failed; PostgreSQL 18 volume '$SOURCE_VOLUME' is preserved" >&2
    if [ -f "$BACKUP_FILE" ]; then
      echo "upgrade: logical backup is at $BACKUP_FILE" >&2
    fi
    if [ "$CUTOVER" -eq 0 ] && [ -n "$SOURCE_VOLUME" ]; then
      echo "upgrade: restoring PostgreSQL 18 Compose service and previously running apps" >&2
      if POSTGRES_IMAGE="$SOURCE_IMAGE" POSTGRES_DATA_VOLUME="$SOURCE_VOLUME" POSTGRES_DATA_VOLUME_EXTERNAL=true \
        compose up -d --no-deps --wait --wait-timeout 120 postgres; then
        if [ "$APPS_STOPPED" -eq 1 ] && [ "${#APP_SERVICES[@]}" -gt 0 ]; then
          compose start "${APP_SERVICES[@]}" >/dev/null || echo "upgrade: unable to restart all previously running app services" >&2
        fi
      else
        echo "upgrade: could not restart PostgreSQL 18 automatically; use the local-development guide's rollback steps" >&2
      fi
    elif [ "$CUTOVER" -eq 1 ]; then
      echo "upgrade: rollback with POSTGRES_IMAGE=postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71 POSTGRES_DATA_VOLUME=$SOURCE_VOLUME POSTGRES_DATA_VOLUME_EXTERNAL=true docker compose up -d postgres postgres-init" >&2
    fi
  fi
  exit "$status"
}
trap cleanup EXIT

mapfile -t APP_SERVICES < <(
  compose ps --status running --services |
    awk 'NF && $0 != "postgres" && $0 != "postgres-init"'
)
if [ "${#APP_SERVICES[@]}" -gt 0 ]; then
  APPS_STOPPED=1
  compose stop "${APP_SERVICES[@]}"
fi
compose stop postgres

echo "upgrade: temporarily starting existing volume '$SOURCE_VOLUME' with PostgreSQL 18"
docker run --detach --name "$SOURCE_CONTAINER" \
  -e POSTGRES_USER=keycloak \
  -e POSTGRES_PASSWORD=keycloak \
  -e POSTGRES_DB=keycloak \
  -v "$SOURCE_VOLUME:/var/lib/postgresql" \
  "$SOURCE_IMAGE" >/dev/null
ready=0
for _ in $(seq 1 90); do
  if docker exec "$SOURCE_CONTAINER" pg_isready -U keycloak -d postgres >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[ "$ready" -eq 1 ] || {
  docker logs "$SOURCE_CONTAINER" >&2 || true
  echo "upgrade: PostgreSQL 18 could not start on the existing data volume" >&2
  exit 1
}
SOURCE_VERSION="$(source_query postgres 'SHOW server_version_num')"
SOURCE_MAJOR="$((SOURCE_VERSION / 10000))"
[ "$SOURCE_MAJOR" -eq 18 ] || {
  echo "upgrade: expected PostgreSQL 18 data, found server_version_num=$SOURCE_VERSION" >&2
  exit 1
}

echo "upgrade: writing protected PostgreSQL 18 backup to $BACKUP_FILE"
docker exec "$SOURCE_CONTAINER" pg_dumpall -U keycloak --quote-all-identifiers > "$BACKUP_TMP"
[ -s "$BACKUP_TMP" ] || { echo "upgrade: PostgreSQL 18 dump is empty" >&2; exit 1; }
chmod 600 "$BACKUP_TMP"
mv "$BACKUP_TMP" "$BACKUP_FILE"

SOURCE_DATABASES="$(source_query postgres "SELECT datname || ':' || pg_get_userbyid(datdba) FROM pg_database WHERE NOT datistemplate ORDER BY datname")"
SOURCE_ROLES="$(source_query postgres "SELECT rolname FROM pg_roles WHERE rolname !~ '^pg_' ORDER BY rolname")"

printf '%s\n' "source_volume=$SOURCE_VOLUME" "target_volume=$TARGET_VOLUME" "backup_file=$BACKUP_FILE" \
  "source_major=$SOURCE_MAJOR" "target_image=$TARGET_IMAGE" > "$INFO_FILE"
chmod 600 "$INFO_FILE"

echo "upgrade: initializing isolated PostgreSQL 19 target volume $TARGET_VOLUME"
docker volume create \
  --label "com.docker.compose.project=$SOURCE_PROJECT" \
  --label com.docker.compose.volume=pgdata \
  "$TARGET_VOLUME" >/dev/null
printf 'POSTGRES_USER=%s\nPOSTGRES_PASSWORD=%s\nPOSTGRES_DB=postgres\n' "$UPGRADE_USER" "$UPGRADE_PASSWORD" > "$TARGET_ENV_FILE"
chmod 600 "$TARGET_ENV_FILE"
docker run --detach --name "$TARGET_CONTAINER" \
  --env-file "$TARGET_ENV_FILE" \
  -v "$TARGET_VOLUME:/var/lib/postgresql" \
  "$TARGET_IMAGE" >/dev/null

ready=0
for _ in $(seq 1 90); do
  if docker exec "$TARGET_CONTAINER" pg_isready -U "$UPGRADE_USER" -d postgres >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[ "$ready" -eq 1 ] || {
  docker logs "$TARGET_CONTAINER" >&2 || true
  echo "upgrade: PostgreSQL 19 target did not become ready" >&2
  exit 1
}
TARGET_VERSION="$(target_query postgres 'SHOW server_version_num')"
[ "$((TARGET_VERSION / 10000))" -eq 19 ] || {
  echo "upgrade: target image is not PostgreSQL 19 (server_version_num=$TARGET_VERSION)" >&2
  exit 1
}

echo "upgrade: restoring cluster dump into PostgreSQL 19"
PGPASSWORD="$UPGRADE_PASSWORD" docker exec -i -e PGPASSWORD "$TARGET_CONTAINER" \
  psql -X -U "$UPGRADE_USER" -d template1 --set ON_ERROR_STOP=on < "$BACKUP_FILE"

SOURCE_POSTGRES_OWNER="$(source_query postgres "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname = 'postgres'")"
SOURCE_POSTGRES_OWNER="${SOURCE_POSTGRES_OWNER//\"/\"\"}"
target_query template1 "ALTER DATABASE postgres OWNER TO \"$SOURCE_POSTGRES_OWNER\""

TARGET_DATABASES="$(target_query postgres "SELECT datname || ':' || pg_get_userbyid(datdba) FROM pg_database WHERE NOT datistemplate ORDER BY datname")"
TARGET_ROLES="$(target_query postgres "SELECT rolname FROM pg_roles WHERE rolname !~ '^pg_' AND rolname <> '$UPGRADE_USER' ORDER BY rolname")"
[ "$SOURCE_DATABASES" = "$TARGET_DATABASES" ] || {
  echo "upgrade: database names or owners differ between source and target" >&2
  diff -u <(printf '%s\n' "$SOURCE_DATABASES") <(printf '%s\n' "$TARGET_DATABASES") || true
  exit 1
}
[ "$SOURCE_ROLES" = "$TARGET_ROLES" ] || {
  echo "upgrade: roles differ between source and target" >&2
  diff -u <(printf '%s\n' "$SOURCE_ROLES") <(printf '%s\n' "$TARGET_ROLES") || true
  exit 1
}

while IFS= read -r database; do
  [ -n "$database" ] || continue
  source_counts="$(docker exec -i "$SOURCE_CONTAINER" psql -X -qAt -F '|' --set ON_ERROR_STOP=on \
    -U keycloak -d "$database" -f - < "$COUNTS_SQL")"
  target_counts="$(PGPASSWORD="$UPGRADE_PASSWORD" docker exec -i -e PGPASSWORD "$TARGET_CONTAINER" \
    psql -X -qAt -F '|' --set ON_ERROR_STOP=on -U "$UPGRADE_USER" -d "$database" -f - < "$COUNTS_SQL")"
  [ "$source_counts" = "$target_counts" ] || {
    echo "upgrade: table names or row counts differ in database $database" >&2
    diff -u <(printf '%s\n' "$source_counts") <(printf '%s\n' "$target_counts") || true
    exit 1
  }
done < <(source_query postgres 'SELECT datname FROM pg_database WHERE NOT datistemplate ORDER BY datname')

# Keep the bootstrap superuser, but disable its login after the import.
docker exec "$TARGET_CONTAINER" psql -X -U keycloak -d template1 --set ON_ERROR_STOP=on \
  -c 'ALTER DATABASE template0 OWNER TO keycloak' \
  -c 'ALTER DATABASE template1 OWNER TO keycloak' \
  -c "ALTER ROLE \"$UPGRADE_USER\" NOLOGIN"

echo "upgrade: PostgreSQL 19 verified (databases, owners, roles, and table row counts)"

docker stop --time 30 "$TARGET_CONTAINER" >/dev/null
docker rm "$TARGET_CONTAINER" >/dev/null
TARGET_CONTAINER=""
docker stop --time 30 "$SOURCE_CONTAINER" >/dev/null
docker rm "$SOURCE_CONTAINER" >/dev/null
SOURCE_CONTAINER=""
echo "upgrade: switching the Compose postgres service to PostgreSQL 19"
POSTGRES_IMAGE="$TARGET_IMAGE" POSTGRES_DATA_VOLUME="$TARGET_VOLUME" \
  compose up -d --no-deps --wait --wait-timeout 120 postgres
CUTOVER=1
POSTGRES_IMAGE="$TARGET_IMAGE" POSTGRES_DATA_VOLUME="$TARGET_VOLUME" compose up -d postgres-init

if [ "${#APP_SERVICES[@]}" -gt 0 ]; then
  compose start "${APP_SERVICES[@]}"
  APPS_STOPPED=0
fi

docker volume inspect "$SOURCE_VOLUME" >/dev/null
echo "upgrade: complete"
echo "upgrade: backup: $BACKUP_FILE"
echo "upgrade: retained PostgreSQL 18 volume: $SOURCE_VOLUME"
echo "upgrade: PostgreSQL 19 volume: $TARGET_VOLUME"
echo "upgrade: rollback with POSTGRES_IMAGE=postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71 POSTGRES_DATA_VOLUME=$SOURCE_VOLUME POSTGRES_DATA_VOLUME_EXTERNAL=true docker compose up -d postgres postgres-init"
