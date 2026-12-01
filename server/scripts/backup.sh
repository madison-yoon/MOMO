#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="$APP_DIR/.env"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "루트 .env가 없습니다: $ENV_FILE" >&2
  exit 1
fi

read_env() {
  local key="$1"
  grep -m1 "^$key=" "$ENV_FILE" | cut -d= -f2- || true
}

BACKUP_DIR="$(read_env MOMO_BACKUP_DIR)"
BACKUP_DIR="${BACKUP_DIR:-/opt/momo/backups}"
RETENTION_DAYS="$(read_env MOMO_BACKUP_RETENTION_DAYS)"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
S3_URI="$(read_env MOMO_BACKUP_S3_URI)"
AWS_KMS_KEY_ID="$(read_env MOMO_BACKUP_KMS_KEY_ID)"

if [[ ! "$RETENTION_DAYS" =~ ^[0-9]{1,3}$ ]] || (( RETENTION_DAYS < 1 || RETENTION_DAYS > 365 )); then
  echo "MOMO_BACKUP_RETENTION_DAYS는 1~365 사이의 정수여야 합니다." >&2
  exit 1
fi

mkdir -p "$BACKUP_DIR"
chmod 0700 "$BACKUP_DIR"
TIMESTAMP="$(date -u +%Y%m%dT%H%M%SZ)"
DB_ARCHIVE="$BACKUP_DIR/momo-db-$TIMESTAMP.sql.gz"
POSTER_ARCHIVE="$BACKUP_DIR/momo-posters-$TIMESTAMP.tar.gz"
CHAT_ARCHIVE="$BACKUP_DIR/momo-chat-images-$TIMESTAMP.tar.gz"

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

# Prevent backups from racing a deployment or rollback.
LOCK_FILE="$SCRIPT_DIR/.deploy.lock"
exec 9>"$LOCK_FILE"
if ! flock -n 9; then
  echo "배포 또는 다른 백업 작업이 실행 중입니다." >&2
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "Docker daemon에 접근할 수 없습니다." >&2
  exit 1
fi
if ! dc ps --status running mysql >/dev/null 2>&1; then
  echo "MySQL 컨테이너가 실행 중이지 않습니다." >&2
  exit 1
fi

BACKEND_CID="$(dc ps -q backend)"
if [[ -z "$BACKEND_CID" ]]; then
  echo "백업 대상 백엔드 컨테이너를 찾을 수 없습니다." >&2
  exit 1
fi

volume_for_mount() {
  local destination="$1"
  docker inspect "$BACKEND_CID" --format "{{range .Mounts}}{{if eq .Destination \"$destination\"}}{{.Name}}{{end}}{{end}}"
}

POSTER_VOLUME="$(volume_for_mount /app/momo-data/posters)"
CHAT_VOLUME="$(volume_for_mount /app/momo-data/chat-images)"
if [[ -z "$POSTER_VOLUME" || -z "$CHAT_VOLUME" ]]; then
  echo "포스터/채팅 이미지 영속 볼륨을 확인할 수 없습니다." >&2
  exit 1
fi

TEMP_DB="$DB_ARCHIVE.tmp"
TEMP_POSTERS="$POSTER_ARCHIVE.tmp"
TEMP_CHAT="$CHAT_ARCHIVE.tmp"
BACKEND_WAS_RUNNING=0
FRONTEND_WAS_RUNNING=0
APPLICATION_STOPPED=0

restore_application() {
  local failed=0
  if [[ "$BACKEND_WAS_RUNNING" == "1" ]]; then
    dc up -d --wait --wait-timeout 300 backend || failed=1
  fi
  if [[ "$FRONTEND_WAS_RUNNING" == "1" ]]; then
    dc up -d --wait --wait-timeout 120 frontend || failed=1
  fi
  APPLICATION_STOPPED=0
  if [[ "$failed" == "1" ]]; then
    echo "백업 종료 후 애플리케이션 자동 복구에 실패했습니다. docker compose ps와 로그를 확인하세요." >&2
    return 1
  fi
}

cleanup() {
  local exit_code=$?
  trap - EXIT INT TERM
  if [[ "$APPLICATION_STOPPED" == "1" ]]; then
    restore_application || exit_code=1
  fi
  rm -f "$TEMP_DB" "$TEMP_POSTERS" "$TEMP_CHAT"
  exit "$exit_code"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

BACKEND_WAS_RUNNING="$(dc ps --status running -q backend | grep -q . && echo 1 || echo 0)"
FRONTEND_WAS_RUNNING="$(dc ps --status running -q frontend | grep -q . && echo 1 || echo 0)"
if [[ "$BACKEND_WAS_RUNNING" != "1" || "$FRONTEND_WAS_RUNNING" != "1" ]]; then
  echo "일관된 백업을 위해 backend와 frontend가 모두 실행 중이어야 합니다." >&2
  exit 1
fi

# Stop write traffic so the DB dump and uploaded-file archives represent one consistent point in time.
dc stop frontend backend
APPLICATION_STOPPED=1

echo "MySQL 및 파일 볼륨의 일관된 시점 백업 시작"
if ! dc exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysqldump -uroot --single-transaction --routines --triggers --events --hex-blob --default-character-set=utf8mb4 --databases "$MYSQL_DATABASE"' | gzip -9 > "$TEMP_DB"; then
  echo "MySQL 덤프 실패" >&2
  exit 1
fi
gzip -t "$TEMP_DB"
mv "$TEMP_DB" "$DB_ARCHIVE"

echo "파일 볼륨 백업 시작"
docker run --rm --network none -v "$POSTER_VOLUME:/data:ro" -v "$BACKUP_DIR:/backup" alpine:3.22   sh -c "tar -czf '/backup/$(basename "$TEMP_POSTERS")' -C /data ."
docker run --rm --network none -v "$CHAT_VOLUME:/data:ro" -v "$BACKUP_DIR:/backup" alpine:3.22   sh -c "tar -czf '/backup/$(basename "$TEMP_CHAT")' -C /data ."
tar -tzf "$TEMP_POSTERS" >/dev/null
tar -tzf "$TEMP_CHAT" >/dev/null
mv "$TEMP_POSTERS" "$POSTER_ARCHIVE"
mv "$TEMP_CHAT" "$CHAT_ARCHIVE"

(
  cd "$BACKUP_DIR"
  sha256sum "$(basename "$DB_ARCHIVE")" "$(basename "$POSTER_ARCHIVE")" "$(basename "$CHAT_ARCHIVE")" > "momo-checksums-$TIMESTAMP.sha256"
)

# Restore service availability as soon as the local consistent backup is complete.
restore_application

if [[ -n "$S3_URI" ]]; then
  if ! command -v aws >/dev/null 2>&1; then
    echo "MOMO_BACKUP_S3_URI가 설정됐지만 AWS CLI가 설치되지 않았습니다." >&2
    exit 1
  fi
  S3_TARGET="${S3_URI%/}/$TIMESTAMP/"
  for artifact in "$DB_ARCHIVE" "$POSTER_ARCHIVE" "$CHAT_ARCHIVE" "$BACKUP_DIR/momo-checksums-$TIMESTAMP.sha256"; do
    if [[ -n "$AWS_KMS_KEY_ID" ]]; then
      aws s3 cp "$artifact" "$S3_TARGET" --only-show-errors --sse aws:kms --sse-kms-key-id "$AWS_KMS_KEY_ID"
    else
      aws s3 cp "$artifact" "$S3_TARGET" --only-show-errors --sse AES256
    fi
  done
  echo "S3 백업 업로드 완료: $S3_TARGET"
else
  echo "주의: 백업이 EC2 로컬 디스크에만 저장됐습니다. 인스턴스 장애 대비를 위해 MOMO_BACKUP_S3_URI 설정을 권장합니다." >&2
fi

find "$BACKUP_DIR" -maxdepth 1 -type f -name 'momo-*' -mtime +"$RETENTION_DAYS" -delete

echo "백업 완료"
printf 'DB: %s\n포스터: %s\n채팅 이미지: %s\n' "$DB_ARCHIVE" "$POSTER_ARCHIVE" "$CHAT_ARCHIVE"
