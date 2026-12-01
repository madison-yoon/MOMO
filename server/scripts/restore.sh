#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="$APP_DIR/.env"
LOCK_FILE="$SCRIPT_DIR/.deploy.lock"

if [[ "${MOMO_RESTORE_CONFIRM:-}" != "YES" ]]; then
  echo "운영 데이터 덮어쓰기를 방지하기 위해 MOMO_RESTORE_CONFIRM=YES를 명시해야 합니다." >&2
  echo "사용법: MOMO_RESTORE_CONFIRM=YES bash server/scripts/restore.sh <db.sql.gz> <posters.tar.gz> <chat-images.tar.gz>" >&2
  exit 2
fi
if [[ $# -ne 3 || ! -f "$1" || ! -f "$2" || ! -f "$3" ]]; then
  echo "복구할 DB, 포스터, 채팅 이미지 백업 파일 3개를 지정해야 합니다." >&2
  exit 2
fi
if [[ ! -f "$ENV_FILE" ]]; then
  echo "루트 .env가 없습니다: $ENV_FILE" >&2
  exit 1
fi

DB_ARCHIVE="$(realpath "$1")"
POSTER_ARCHIVE="$(realpath "$2")"
CHAT_ARCHIVE="$(realpath "$3")"
DB_NAME="$(basename "$DB_ARCHIVE")"
POSTER_NAME="$(basename "$POSTER_ARCHIVE")"
CHAT_NAME="$(basename "$CHAT_ARCHIVE")"

if [[ ! "$DB_NAME" =~ ^momo-db-([0-9]{8}T[0-9]{6}Z)\.sql\.gz$ ]]; then
  echo "DB 백업 파일명이 MOMO 백업 형식과 일치하지 않습니다." >&2
  exit 1
fi
TIMESTAMP="${BASH_REMATCH[1]}"
if [[ "$POSTER_NAME" != "momo-posters-$TIMESTAMP.tar.gz" || "$CHAT_NAME" != "momo-chat-images-$TIMESTAMP.tar.gz" ]]; then
  echo "세 백업 파일의 타임스탬프가 일치하지 않습니다." >&2
  exit 1
fi
BACKUP_DIR="$(dirname "$DB_ARCHIVE")"
CHECKSUM_FILE="$BACKUP_DIR/momo-checksums-$TIMESTAMP.sha256"
if [[ ! -f "$CHECKSUM_FILE" ]]; then
  echo "백업 체크섬 파일이 없습니다: $CHECKSUM_FILE" >&2
  exit 1
fi
(
  cd "$BACKUP_DIR"
  sha256sum --check "$(basename "$CHECKSUM_FILE")"
)
gzip -t "$DB_ARCHIVE"
tar -tzf "$POSTER_ARCHIVE" >/dev/null
tar -tzf "$CHAT_ARCHIVE" >/dev/null

exec 9>"$LOCK_FILE"
if ! flock -n 9; then
  echo "배포 또는 백업 작업이 실행 중입니다. 복구를 중단합니다." >&2
  exit 1
fi

read_env() {
  local key="$1"
  grep -m1 "^$key=" "$ENV_FILE" | cut -d= -f2- || true
}
EC2_PROFILE="$(read_env MOMO_EC2_PROFILE)"
EC2_PROFILE="${EC2_PROFILE:-micro}"
RAG_ENABLED="$(read_env RAG_ENABLED)"
RAG_ENABLED="${RAG_ENABLED:-false}"
case "$EC2_PROFILE" in micro|standard) ;; *) echo "MOMO_EC2_PROFILE은 micro 또는 standard만 허용합니다." >&2; exit 1 ;; esac
if [[ "$EC2_PROFILE" == "micro" && "$RAG_ENABLED" == "true" ]]; then
  echo "micro 프로파일에서는 RAG를 실행할 수 없습니다." >&2
  exit 1
fi

compose_files=(-f "$APP_DIR/docker-compose.deploy.yml")
if [[ "$EC2_PROFILE" == "micro" ]]; then
  compose_files+=(-f "$APP_DIR/docker-compose.micro.yml")
fi
if [[ "$RAG_ENABLED" == "true" ]]; then
  export COMPOSE_PROFILES=rag
fi
dc() {
  docker compose --project-directory "$APP_DIR" --env-file "$ENV_FILE" "${compose_files[@]}" "$@"
}
if ! docker info >/dev/null 2>&1; then
  echo "Docker daemon에 접근할 수 없습니다." >&2
  exit 1
fi
if ! dc config --quiet; then
  echo "운영 Compose 설정 검증에 실패했습니다." >&2
  exit 1
fi

BACKEND_CID="$(dc ps -aq backend | head -n1)"
if [[ -z "$BACKEND_CID" ]]; then
  echo "볼륨 식별에 필요한 backend 컨테이너가 없습니다. 운영 이미지를 먼저 준비해야 합니다." >&2
  exit 1
fi

volume_for_mount() {
  local destination="$1"
  docker inspect "$BACKEND_CID" --format "{{range .Mounts}}{{if eq .Destination \"$destination\"}}{{.Name}}{{end}}{{end}}"
}
POSTER_VOLUME="$(volume_for_mount /app/momo-data/posters)"
CHAT_VOLUME="$(volume_for_mount /app/momo-data/chat-images)"
if [[ -z "$POSTER_VOLUME" || -z "$CHAT_VOLUME" ]]; then
  echo "복구 대상의 영속 볼륨을 확인할 수 없습니다." >&2
  exit 1
fi

echo "복구 대상:"
printf '  DB: %s\n  Poster volume: %s\n  Chat image volume: %s\n' "$DB_NAME" "$POSTER_VOLUME" "$CHAT_VOLUME"
echo "현재 DB 및 파일 볼륨의 데이터가 이 백업 시점 데이터로 대체됩니다."

# Stop write traffic before replacing any database or file data.
dc stop frontend backend
if ! dc up -d --wait --wait-timeout 180 mysql; then
  echo "MySQL이 healthy 상태가 아닙니다. 데이터 복구를 중단했습니다." >&2
  exit 1
fi

echo "MySQL 복구 중"
if ! gzip -dc "$DB_ARCHIVE" | dc exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot'; then
  echo "MySQL 복구 실패. frontend/backend는 중지 상태로 남겨 두었습니다." >&2
  exit 1
fi

restore_volume() {
  local volume="$1"
  local archive_name="$2"
  docker run --rm --network none \
    -e ARCHIVE_NAME="$archive_name" \
    -v "$volume:/data" \
    -v "$BACKUP_DIR:/backup:ro" \
    alpine:3.22 sh -c '
      set -eu
      find /data -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +
      tar -xzf "/backup/$ARCHIVE_NAME" --no-same-owner -C /data
      chown -R 10001:10001 /data
    '
}

echo "포스터 볼륨 복구 중"
restore_volume "$POSTER_VOLUME" "$POSTER_NAME"
echo "채팅 이미지 볼륨 복구 중"
restore_volume "$CHAT_VOLUME" "$CHAT_NAME"

echo "Flyway 및 Hibernate 스키마 검증을 위해 backend를 기동합니다."
if ! dc up -d --wait --wait-timeout 300 backend; then
  echo "복구 데이터로 백엔드 기동에 실패했습니다. frontend는 중지 상태로 남겨 두었습니다." >&2
  exit 1
fi
if ! dc exec -T mysql sh /usr/local/bin/mysql-schema-check.sh; then
  echo "복구 후 필수 DB 스키마 검증에 실패했습니다. frontend는 중지 상태로 남겨 두었습니다." >&2
  exit 1
fi
if ! dc up -d --wait --wait-timeout 120 frontend; then
  echo "복구 후 frontend 기동에 실패했습니다." >&2
  exit 1
fi

echo "복구 완료: $TIMESTAMP"
dc ps
