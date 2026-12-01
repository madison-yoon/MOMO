#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
STATE_FILE="$SCRIPT_DIR/.deploy-state"
LOCK_FILE="$SCRIPT_DIR/.deploy.lock"
ENV_FILE="$APP_DIR/.env"

if [[ $# -ne 1 || ! "$1" =~ ^[0-9a-f]{40}$ ]]; then
  echo "사용법: bash server/scripts/deploy.sh <40자리-commit-sha>" >&2
  exit 2
fi
RELEASE_SHA="$1"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "루트 .env가 없습니다: $ENV_FILE" >&2
  exit 1
fi

read_env() {
  local key="$1"
  local value
  value="$(grep -m1 "^$key=" "$ENV_FILE" | cut -d= -f2- || true)"
  printf '%s' "$value"
}

HTTPS_ENABLED="$(read_env MOMO_HTTPS_ENABLED)"
PUBLIC_URL="$(read_env MOMO_PUBLIC_URL)"
DOMAIN="$(read_env MOMO_DOMAIN)"
FIREBASE_HOST_PATH="$(read_env FIREBASE_CREDENTIALS_HOST_PATH)"
if [[ -z "$FIREBASE_HOST_PATH" ]]; then
  FIREBASE_HOST_PATH="./config/firebase-service-account.json"
fi
if [[ "$FIREBASE_HOST_PATH" != /* ]]; then
  FIREBASE_HOST_PATH="$APP_DIR/$FIREBASE_HOST_PATH"
fi
if [[ ! -f "$FIREBASE_HOST_PATH" ]]; then
  echo "Firebase 서비스 계정 파일이 없습니다. .env의 FIREBASE_CREDENTIALS_HOST_PATH를 확인하세요." >&2
  exit 1
fi
CURRENT_SHA=""
if [[ -f "$STATE_FILE" ]]; then
  CURRENT_SHA="$(sed -n 's/^CURRENT_SHA=//p' "$STATE_FILE" | head -n1)"
fi

if [[ ! "$PUBLIC_URL" =~ ^https?://[^[:space:]]+$ ]]; then
  echo ".env의 MOMO_PUBLIC_URL에 유효한 http:// 또는 https:// 주소를 설정해야 합니다." >&2
  exit 1
fi
if [[ -n "$CURRENT_SHA" && ! "$CURRENT_SHA" =~ ^[0-9a-f]{40}$ ]]; then
  echo "배포 상태 파일의 CURRENT_SHA 형식이 올바르지 않습니다." >&2
  exit 1
fi
if [[ "$HTTPS_ENABLED" == "true" ]]; then
  if [[ ! -f "$APP_DIR/nginx/https.conf" ]]; then
    echo "HTTPS 설정 파일이 없습니다. render-https-config.sh를 먼저 실행하세요." >&2
    exit 1
  fi
  if [[ ! -f "/etc/letsencrypt/live/$DOMAIN/fullchain.pem" || ! -f "/etc/letsencrypt/live/$DOMAIN/privkey.pem" ]]; then
    echo "Let's Encrypt 인증서가 없습니다: /etc/letsencrypt/live/$DOMAIN" >&2
    exit 1
  fi
fi

exec 9>"$LOCK_FILE"
if ! flock -n 9; then
  echo "다른 배포 작업이 실행 중입니다." >&2
  exit 1
fi

compose_files=(-f "$APP_DIR/docker-compose.deploy.yml")
if [[ "$HTTPS_ENABLED" == "true" ]]; then
  compose_files+=(-f "$APP_DIR/docker-compose.https.yml")
fi

dc() {
  docker compose --project-directory "$APP_DIR" --env-file "$ENV_FILE" "${compose_files[@]}" "$@"
}

export MOMO_BACKEND_IMAGE="ghcr.io/madison-yoon/momo-backend:$RELEASE_SHA"
export MOMO_FRONTEND_IMAGE="ghcr.io/madison-yoon/momo-frontend:$RELEASE_SHA"
export MOMO_RAG_IMAGE="ghcr.io/madison-yoon/momo-rag:$RELEASE_SHA"

restore_last_good() {
  if [[ -z "$CURRENT_SHA" ]]; then
    echo "이전 성공 배포가 없어 자동 복구할 이미지가 없습니다. 실패한 서비스 컨테이너를 중지합니다." >&2
    dc down
    return 1
  fi
  echo "이전 성공 버전 $CURRENT_SHA 로 복구합니다."
  export MOMO_BACKEND_IMAGE="ghcr.io/madison-yoon/momo-backend:$CURRENT_SHA"
  export MOMO_FRONTEND_IMAGE="ghcr.io/madison-yoon/momo-frontend:$CURRENT_SHA"
  export MOMO_RAG_IMAGE="ghcr.io/madison-yoon/momo-rag:$CURRENT_SHA"
  dc pull
  dc up -d --wait --wait-timeout 300
}

if ! docker info >/dev/null 2>&1; then
  echo "Docker daemon에 접근할 수 없습니다. Docker 서비스와 사용자 권한을 확인하세요." >&2
  exit 1
fi
if ! dc config --quiet; then
  echo "운영 Compose 설정 검증에 실패했습니다. 이미지 배포를 중단합니다." >&2
  exit 1
fi

echo "배포 이미지: $RELEASE_SHA"
if ! dc pull; then
  echo "이미지 다운로드 실패. 기존 컨테이너는 변경하지 않았습니다." >&2
  exit 1
fi

# Start the persistent database first and refuse to deploy the app onto an empty schema.
if ! dc up -d --wait --wait-timeout 180 mysql; then
  echo "MySQL이 healthy 상태가 아닙니다. 백엔드 배포를 중단합니다." >&2
  exit 1
fi
if ! dc exec -T mysql sh -c 'export MYSQL_PWD="$MYSQL_PASSWORD"; tables=$(mysql -u"$MYSQL_USER" "$MYSQL_DATABASE" -Nse "SHOW TABLES" 2>/dev/null | wc -l); test "$tables" -gt 0'; then
  echo "운영 DB에 테이블이 없습니다. 기존 DB 덤프를 복원하거나 스키마 마이그레이션을 완료한 뒤 다시 배포하세요." >&2
  exit 1
fi

if ! dc up -d --wait --wait-timeout 300; then
  echo "서비스 healthcheck 실패." >&2
  restore_last_good || true
  exit 1
fi

if ! curl -fsS --retry 5 --retry-delay 3 --retry-connrefused --max-time 15 "$PUBLIC_URL/" -o /dev/null; then
  echo "홈페이지 스모크 테스트 실패." >&2
  restore_last_good || true
  exit 1
fi
if ! curl -fsS --retry 5 --retry-delay 3 --retry-connrefused --max-time 15 "$PUBLIC_URL/api/auth/exists/id/momo-deploy-health-check" -o /dev/null; then
  echo "Spring API 스모크 테스트 실패." >&2
  restore_last_good || true
  exit 1
fi

TEMP_STATE="$(mktemp)"
{
  printf 'CURRENT_SHA=%s\n' "$RELEASE_SHA"
  printf 'PREVIOUS_SHA=%s\n' "$CURRENT_SHA"
} > "$TEMP_STATE"
install -m 0600 "$TEMP_STATE" "$STATE_FILE"
rm -f "$TEMP_STATE"

echo "배포 성공: $RELEASE_SHA"
dc ps
