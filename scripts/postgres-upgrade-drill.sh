#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="$(mktemp -d)"
PROJECT="ojc-pg-upgrade-$$"
SOURCE_VOLUME="${PROJECT}_pgdata18"
TARGET_VOLUME="${PROJECT}_pgdata19"
SOURCE_IMAGE="postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71"
TARGET_IMAGE="postgres:19-alpine@sha256:cac45fb483caee3668946088a1c0532db89d5285c28dbfeac889b4068296e06f"
COMPOSE_FILE="$WORK/docker-compose.yml"
SOURCE_CHECK_CONTAINER="${PROJECT}-source-check"

command -v docker >/dev/null 2>&1 || { echo "upgrade drill: Docker is required" >&2; exit 1; }
docker info >/dev/null 2>&1 || { echo "upgrade drill: Docker daemon is unavailable" >&2; exit 1; }

cleanup() {
  docker rm -f "$SOURCE_CHECK_CONTAINER" >/dev/null 2>&1 || true
  docker compose --project-name "$PROJECT" --project-directory "$WORK" -f "$COMPOSE_FILE" \
    down --volumes --remove-orphans >/dev/null 2>&1 || true
  docker volume rm "$TARGET_VOLUME" >/dev/null 2>&1 || true
  docker volume rm "$SOURCE_VOLUME" >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT

cat > "$COMPOSE_FILE" <<EOF
services:
  postgres:
    image: \${POSTGRES_IMAGE:-$SOURCE_IMAGE}
    environment:
      POSTGRES_DB: keycloak
      POSTGRES_USER: keycloak
      POSTGRES_PASSWORD: keycloak
    volumes:
      - pgdata:/var/lib/postgresql
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U keycloak -d keycloak"]
      interval: 1s
      timeout: 1s
      retries: 90
  postgres-init:
    image: \${POSTGRES_IMAGE:-$SOURCE_IMAGE}
    depends_on:
      postgres:
        condition: service_healthy
    environment:
      PGPASSWORD: keycloak
    volumes:
      - '$ROOT/infrastructure/postgres/ensure-openjcockpit-db.sh:/ensure-openjcockpit-db.sh:ro'
    command: ["/bin/sh", "/ensure-openjcockpit-db.sh"]
    restart: "no"
volumes:
  pgdata:
    name: \${POSTGRES_DATA_VOLUME:-$SOURCE_VOLUME}
EOF

compose() {
  docker compose --project-name "$PROJECT" --project-directory "$WORK" -f "$COMPOSE_FILE" "$@"
}

export POSTGRES_IMAGE="$SOURCE_IMAGE"
export POSTGRES_DATA_VOLUME="$SOURCE_VOLUME"
compose up -d postgres >/dev/null
SOURCE="$(compose ps --status running --quiet postgres)"
[ -n "$SOURCE" ] || { echo "upgrade drill: PostgreSQL 18 source failed to start" >&2; exit 1; }

ready=0
for _ in $(seq 1 90); do
  if docker exec "$SOURCE" pg_isready -U keycloak -d keycloak >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[ "$ready" -eq 1 ] || { echo "upgrade drill: PostgreSQL 18 source did not become ready" >&2; exit 1; }

for database in keycloak openjcockpit embabel litellm; do
  if [ "$database" != keycloak ]; then
    docker exec "$SOURCE" psql -X -U keycloak -d postgres -v ON_ERROR_STOP=1 \
      -c "CREATE ROLE ${database}_app LOGIN PASSWORD '${database}_app'" \
      -c "CREATE DATABASE $database OWNER ${database}_app" >/dev/null
  fi
  docker exec "$SOURCE" psql -X -U keycloak -d "$database" -v ON_ERROR_STOP=1 \
    -c 'CREATE TABLE upgrade_marker(id integer PRIMARY KEY, note text NOT NULL)' \
    -c "INSERT INTO upgrade_marker VALUES (1, '$database-before-upgrade')" >/dev/null
done

POSTGRES_UPGRADE_IMAGE="$TARGET_IMAGE" bash "$ROOT/scripts/upgrade-local-postgres-18-to-19.sh" \
  --compose-file "$COMPOSE_FILE" \
  --project-name "$PROJECT" \
  --target-volume "$TARGET_VOLUME" \
  --backup-dir "$WORK/backups" \
  --yes

UPGRADED="$(compose ps --status running --quiet postgres)"
[ -n "$UPGRADED" ] || { echo "upgrade drill: PostgreSQL 19 Compose service failed to start" >&2; exit 1; }
target_version="$(docker exec "$UPGRADED" psql -X -qAt -U keycloak -d postgres -c 'SHOW server_version_num')"
[ "$((target_version / 10000))" -eq 19 ] || {
  echo "upgrade drill: Compose did not cut over to PostgreSQL 19" >&2
  exit 1
}

docker run --detach --name "$SOURCE_CHECK_CONTAINER" -v "$SOURCE_VOLUME:/var/lib/postgresql" \
  "$SOURCE_IMAGE" >/dev/null
ready=0
for _ in $(seq 1 90); do
  if docker exec "$SOURCE_CHECK_CONTAINER" pg_isready -U keycloak -d keycloak >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
[ "$ready" -eq 1 ] || { echo "upgrade drill: retained PostgreSQL 18 volume did not start" >&2; exit 1; }
source_version="$(docker exec "$SOURCE_CHECK_CONTAINER" psql -X -qAt -U keycloak -d postgres -c 'SHOW server_version_num')"
[ "$((source_version / 10000))" -eq 18 ] || {
  echo "upgrade drill: source PostgreSQL 18 volume was not preserved" >&2
  exit 1
}

for database in keycloak openjcockpit embabel litellm; do
  source_marker="$(docker exec "$SOURCE_CHECK_CONTAINER" psql -X -qAt -U keycloak -d "$database" -c 'SELECT note FROM upgrade_marker WHERE id=1')"
  target_marker="$(docker exec "$UPGRADED" psql -X -qAt -U keycloak -d "$database" -c 'SELECT note FROM upgrade_marker WHERE id=1')"
  [ "$source_marker" = "$database-before-upgrade" ] || {
    echo "upgrade drill: source marker missing in $database" >&2
    exit 1
  }
  [ "$target_marker" = "$source_marker" ] || {
    echo "upgrade drill: restored marker mismatch in $database" >&2
    exit 1
  }
  echo "upgrade drill: PASS $database"
done

echo "upgrade drill: PostgreSQL 18 source preserved; PostgreSQL 19 Compose cutover verified"
