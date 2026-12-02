#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
STATE_FILE="$SCRIPT_DIR/.deploy-state"
source "$SCRIPT_DIR/deploy-helpers.sh"
LOCK_FILE="$SCRIPT_DIR/.deploy.lock"
ENV_FILE="$APP_DIR/.env"

if [[ $# -lt 1 || ! "$1" =~ ^[0-9a-f]{40}$ ]]; then
  echo "사용법: bash server/scripts/deploy.sh <40자리-commit-sha> [--initialize-empty-db <DB명>]" >&2
  exit 2
fi
RELEASE_SHA="$1"
INITIALIZE_DB=""
if [[ $# -ne 1 ]]; then
  if [[ $# -ne 3 || "$2" != "--initialize-empty-db" || ! "$3" =~ ^[a-zA-Z][a-zA-Z0-9_]{0,63}$ ]]; then
    echo "신규 설치는 --initialize-empty-db <DB명>을 명시해야 합니다." >&2
    exit 2
  fi
  INITIALIZE_DB="$3"
fi

if [[ ! -f "$ENV_FILE" ]]; then
  echo "루트 .env가 없습니다: $ENV_FILE" >&2
  exit 1
fi

read_env() {
  local key="$1"
  local value
  value="$(grep -m1 "^$key=" "$ENV_FILE" | cut -d= -f2- || true)"
  # Accept a Windows-authored .env without treating its CR as part of a flag/path.
  value="${value%$'\r'}"
  printf '%s' "$value"
}

HTTPS_ENABLED="$(read_env MOMO_HTTPS_ENABLED)"
PUBLIC_URL="$(read_env MOMO_PUBLIC_URL)"
DOMAIN="$(read_env MOMO_DOMAIN)"
EC2_PROFILE="$(read_env MOMO_EC2_PROFILE)"
EC2_PROFILE="${EC2_PROFILE:-micro}"
RAG_ENABLED="$(read_env RAG_ENABLED)"
RAG_ENABLED="${RAG_ENABLED:-false}"
RAG_ENGINE="$(read_env RAG_ENGINE)"
RAG_ENGINE="${RAG_ENGINE:-stub}"
FIREBASE_HOST_PATH="$(read_env FIREBASE_CREDENTIALS_HOST_PATH)"

case "$RAG_ENABLED" in
  true|false) ;;
  *)
    echo "RAG_ENABLED는 true 또는 false만 허용합니다." >&2
    exit 1
    ;;
esac
# Keep Docker Compose interpolation aligned with the validated .env value even
# when the operator's interactive shell exports a conflicting variable.
export RAG_ENABLED
case "$RAG_ENGINE" in
  stub|atlas) ;;
  *)
    echo "RAG_ENGINE은 stub 또는 atlas만 허용합니다." >&2
    exit 1
    ;;
esac
if [[ "$RAG_ENABLED" == "true" && "$RAG_ENGINE" == "atlas" ]]; then
  if [[ -z "$(read_env OPENAI_API_KEY)" || -z "$(read_env MONGODB_URI)" ]]; then
    echo "Atlas RAG를 활성화하려면 .env에 OPENAI_API_KEY와 MONGODB_URI를 설정해야 합니다." >&2
    exit 1
  fi
fi
case "$EC2_PROFILE" in
  micro) ;;
  *)
    echo "이 배포의 EC2 인스턴스 목표는 t3.micro로 고정되어 있습니다. MOMO_EC2_PROFILE=micro만 허용합니다." >&2
    exit 1
    ;;
esac
if [[ -z "$FIREBASE_HOST_PATH" ]]; then
  FIREBASE_HOST_PATH="./momo-backend/config/firebase-service-account.json"
fi
if [[ "$FIREBASE_HOST_PATH" != /* ]]; then
  FIREBASE_HOST_PATH="$APP_DIR/$FIREBASE_HOST_PATH"
fi
if [[ ! -f "$FIREBASE_HOST_PATH" ]]; then
  echo "Firebase 서비스 계정 파일이 없습니다. .env의 FIREBASE_CREDENTIALS_HOST_PATH를 확인하세요." >&2
  exit 1
fi
CURRENT_SHA=""
LAST_GOOD_EC2_PROFILE=""
LAST_GOOD_RAG_ENABLED=""
LAST_GOOD_RAG_ENGINE=""
LAST_GOOD_HTTPS_ENABLED=""
read_state() {
  local key="$1"
  grep -m1 "^$key=" "$STATE_FILE" | cut -d= -f2- || true
}
if [[ -f "$STATE_FILE" ]]; then
  CURRENT_SHA="$(read_state CURRENT_SHA)"
  LAST_GOOD_EC2_PROFILE="$(read_state CURRENT_EC2_PROFILE)"
  LAST_GOOD_RAG_ENABLED="$(read_state CURRENT_RAG_ENABLED)"
  LAST_GOOD_RAG_ENGINE="$(read_state CURRENT_RAG_ENGINE)"
  LAST_GOOD_HTTPS_ENABLED="$(read_state CURRENT_HTTPS_ENABLED)"
fi
# Older state files stored only the SHA. Preserve their current deployment mode
# as the safest available rollback assumption.
LAST_GOOD_EC2_PROFILE="${LAST_GOOD_EC2_PROFILE:-$EC2_PROFILE}"
LAST_GOOD_RAG_ENABLED="${LAST_GOOD_RAG_ENABLED:-$RAG_ENABLED}"
LAST_GOOD_RAG_ENGINE="${LAST_GOOD_RAG_ENGINE:-$RAG_ENGINE}"
LAST_GOOD_HTTPS_ENABLED="${LAST_GOOD_HTTPS_ENABLED:-$HTTPS_ENABLED}"

case "$HTTPS_ENABLED" in
  true|false) ;;
  *)
    echo ".env의 MOMO_HTTPS_ENABLED는 true 또는 false만 허용합니다." >&2
    exit 1
    ;;
esac

if [[ "$HTTPS_ENABLED" == "true" ]]; then
  if [[ -z "$DOMAIN" || ! "$PUBLIC_URL" =~ ^https://[^[:space:]]+$ ]]; then
    echo "HTTPS 운영 배포에서는 MOMO_DOMAIN과 https:// 도메인 주소가 필요합니다." >&2
    exit 1
  fi
  if [[ "$PUBLIC_URL" != "https://$DOMAIN" && "$PUBLIC_URL" != "https://$DOMAIN/" ]]; then
    echo "HTTPS 운영 공개 주소는 https://MOMO_DOMAIN과 일치해야 합니다." >&2
    exit 1
  fi
else
  if [[ ! "$PUBLIC_URL" =~ ^https?://[^[:space:]]+$ ]]; then
    echo ".env의 MOMO_PUBLIC_URL에 유효한 http:// 또는 https:// 주소를 설정해야 합니다." >&2
    exit 1
  fi
fi
if [[ -n "$CURRENT_SHA" && ! "$CURRENT_SHA" =~ ^[0-9a-f]{40}$ ]]; then
  echo "배포 상태 파일의 CURRENT_SHA 형식이 올바르지 않습니다." >&2
  exit 1
fi

DDL_AUTO="$(read_env SPRING_JPA_HIBERNATE_DDL_AUTO)"
if [[ -n "$DDL_AUTO" && "$DDL_AUTO" != "validate" ]]; then
  echo "운영 배포에서는 SPRING_JPA_HIBERNATE_DDL_AUTO=validate만 허용합니다." >&2
  exit 1
fi
export SPRING_JPA_HIBERNATE_DDL_AUTO=validate
if [[ -n "$INITIALIZE_DB" ]]; then
  if [[ -n "$CURRENT_SHA" ]]; then
    echo "성공 배포 이력이 있는 환경은 초기화할 수 없습니다. 일반 배포 명령을 사용하세요." >&2
    exit 1
  fi
  # Empty schemas are created by B+V SQL, never by a baseline history marker.
  export SPRING_FLYWAY_ENABLED=true
  export SPRING_FLYWAY_BASELINE_ON_MIGRATE=false
fi

WEB_PORT="$(read_env WEB_PORT)"
WEB_PORT="${WEB_PORT:-80}"
if [[ ! "$WEB_PORT" =~ ^[0-9]{1,5}$ ]] || (( WEB_PORT < 1 || WEB_PORT > 65535 )); then
  echo ".env의 WEB_PORT 값이 올바르지 않습니다." >&2
  exit 1
fi
LOCAL_HTTP_URL="http://127.0.0.1:$WEB_PORT"
LOCAL_SMOKE_URL="$LOCAL_HTTP_URL"
CURL_RESOLVE=()
if [[ "$HTTPS_ENABLED" == "true" ]]; then
  LOCAL_SMOKE_URL="https://$DOMAIN"
  CURL_RESOLVE=(--resolve "$DOMAIN:443:127.0.0.1")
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
if [[ "$EC2_PROFILE" == "micro" ]]; then
  compose_files+=(-f "$APP_DIR/docker-compose.micro.yml")
fi
if [[ "$HTTPS_ENABLED" == "true" ]]; then
  compose_files+=(-f "$APP_DIR/docker-compose.https.yml")
fi

# Only start the separate RAG container when the application RAG feature is enabled.
if [[ "$RAG_ENABLED" == "true" ]]; then
  export COMPOSE_PROFILES=rag
else
  unset COMPOSE_PROFILES || true
fi

dc() {
  docker compose --project-directory "$APP_DIR" --env-file "$ENV_FILE" "${compose_files[@]}" "$@"
}
empty_db_check() {
  dc exec -T -e "MOMO_EXPECTED_DATABASE=$INITIALIZE_DB" mysql sh < "$SCRIPT_DIR/mysql-empty-check.sh"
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

  echo "이전 성공 버전 $CURRENT_SHA 및 리소스 프로파일로 복구합니다."
  compose_files=(-f "$APP_DIR/docker-compose.deploy.yml")
  if [[ "$LAST_GOOD_EC2_PROFILE" == "micro" ]]; then
    compose_files+=(-f "$APP_DIR/docker-compose.micro.yml")
  fi
  if [[ "$LAST_GOOD_HTTPS_ENABLED" == "true" ]]; then
    compose_files+=(-f "$APP_DIR/docker-compose.https.yml")
  fi

  export RAG_ENABLED="$LAST_GOOD_RAG_ENABLED"
  export RAG_ENGINE="$LAST_GOOD_RAG_ENGINE"
  if [[ "$LAST_GOOD_RAG_ENABLED" == "true" ]]; then
    export COMPOSE_PROFILES=rag
  else
    unset COMPOSE_PROFILES || true
    EXISTING_RAG_CID="$(dc --profile rag ps -aq rag)"
    if [[ -n "$EXISTING_RAG_CID" ]]; then
      dc --profile rag stop rag || true
      dc --profile rag rm -f rag || true
    fi
  fi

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

# The last-good mode is inferred from the currently running frontend container.
# This repairs stale .deploy-state flags without changing the running service.
LIVE_HTTPS_ENABLED=""
if LIVE_HTTPS_ENABLED="$(momo_detect_live_https_mode)"; then
  if [[ "$LAST_GOOD_HTTPS_ENABLED" != "$LIVE_HTTPS_ENABLED" ]]; then
    echo "배포 상태 파일의 HTTPS 값($LAST_GOOD_HTTPS_ENABLED)과 실행 중 Frontend 포트 구성이 다릅니다. 실제 포트 구성($LIVE_HTTPS_ENABLED)을 복구 기준으로 사용합니다."
  fi
  LAST_GOOD_HTTPS_ENABLED="$LIVE_HTTPS_ENABLED"
fi

MEM_TOTAL_KB="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo)"
SWAP_TOTAL_KB="$(awk '/^SwapTotal:/ {print $2}' /proc/meminfo)"
if [[ "$EC2_PROFILE" == "micro" ]]; then
  if (( MEM_TOTAL_KB < 800000 )); then
    echo "micro 프로파일은 최소 800 MiB RAM이 필요합니다." >&2
    exit 1
  fi
  REQUIRED_SWAP_KB=524288
  if [[ "$RAG_ENABLED" == "true" ]]; then
    REQUIRED_SWAP_KB=1048576
  fi
  if (( SWAP_TOTAL_KB < REQUIRED_SWAP_KB )); then
    if [[ "$RAG_ENABLED" == "true" ]]; then
      echo "t3.micro에서 RAG를 활성화하려면 1 GiB 이상의 활성 Swap이 필요합니다. server/scripts/configure-swap.sh를 먼저 실행하세요." >&2
    else
      echo "micro 프로파일은 512 MiB 이상의 Swap이 필요합니다. server/scripts/configure-swap.sh를 먼저 실행하세요." >&2
    fi
    exit 1
  fi
fi

if ! dc config --quiet; then
  echo "운영 Compose 설정 검증에 실패했습니다. 이미지 배포를 중단합니다." >&2
  exit 1
fi
if [[ -n "$INITIALIZE_DB" && -n "$(dc ps -aq backend)" ]]; then
  echo "Backend 컨테이너가 있는 환경은 신규 설치 대상이 아닙니다. 초기화를 중단합니다." >&2
  exit 1
fi
if [[ -n "$INITIALIZE_DB" ]]; then
  # Reject the wrong/non-empty target BEFORE reconciling RAG or running any app.
  if ! dc up -d --wait --wait-timeout 360 mysql || ! empty_db_check; then
    echo "신규 설치 대상 검증 실패. 기존 서비스와 DB를 초기화하지 않습니다." >&2
    exit 1
  fi
fi

echo "배포 이미지: $RELEASE_SHA"
if ! dc pull; then
  echo "이미지 다운로드 실패. 기존 컨테이너는 변경하지 않았습니다." >&2
  exit 1
fi

# Reconcile the optional RAG container with the target profile. Compose does not
# automatically stop a service merely because its profile is no longer selected.
if [[ "$RAG_ENABLED" == "true" ]]; then
  if ! dc up -d --wait --wait-timeout 180 rag; then
    echo "RAG 컨테이너가 healthy 상태가 아닙니다. 백엔드 배포를 중단합니다." >&2
    restore_last_good || true
    exit 1
  fi
else
  EXISTING_RAG_CID="$(dc --profile rag ps -aq rag)"
  if [[ -n "$EXISTING_RAG_CID" ]]; then
    dc --profile rag stop rag
    dc --profile rag rm -f rag
  fi
fi

# Start the persistent database and verify its identity before any migration runs.
if ! dc up -d --wait --wait-timeout 360 mysql; then
  echo "MySQL이 healthy 상태가 아닙니다. 이전 성공 버전으로 복구를 시도합니다." >&2
  restore_last_good || true
  exit 1
fi
if [[ -n "$INITIALIZE_DB" ]]; then
  if ! empty_db_check; then
    echo "지정한 빈 DB가 확인되지 않았습니다. 초기화 및 Backend 시작을 거부합니다." >&2
    # No migration has run. Do not try a previous image or modify this database.
    exit 1
  fi
elif ! dc exec -T mysql sh /usr/local/bin/mysql-baseline-check.sh; then
  echo "기존 MOMO DB가 확인되지 않았습니다. 기존 momo_db 덤프를 복원한 뒤 다시 배포하세요." >&2
  restore_last_good || true
  exit 1
fi

# Spring Boot runs Flyway migrations before Hibernate validate. No update/create is allowed.
if ! dc up -d --wait --wait-timeout 360 backend; then
  echo "백엔드 기동 또는 Flyway 마이그레이션/ Hibernate 스키마 검증 실패." >&2
  restore_last_good || true
  exit 1
fi
if ! dc exec -T mysql sh /usr/local/bin/mysql-schema-check.sh; then
  echo "Flyway 적용 후 필수 DB 스키마 검증에 실패했습니다. 이전 버전으로 롤백하고 원인을 확인하세요." >&2
  restore_last_good || true
  exit 1
fi

# Only expose Nginx after the API and database are healthy.
if ! dc up -d --wait --wait-timeout 180; then
  echo "프런트엔드 또는 전체 서비스 healthcheck 실패." >&2
  restore_last_good || true
  exit 1
fi

# 로드 밸런서·공인 IP·NAT hairpin 동작에 의존하지 않고 EC2 로컬 Nginx 진입점을 검사한다.
if ! curl "${CURL_RESOLVE[@]}" -fsS --retry 5 --retry-delay 3 --retry-connrefused --max-time 15 "$LOCAL_SMOKE_URL/" -o /dev/null; then
  echo "로컬 Nginx 홈페이지 스모크 테스트 실패: $LOCAL_SMOKE_URL" >&2
  restore_last_good || true
  exit 1
fi
if ! curl "${CURL_RESOLVE[@]}" -fsS --retry 5 --retry-delay 3 --retry-connrefused --max-time 15 "$LOCAL_SMOKE_URL/api/auth/exists/id/momo-deploy-health-check" -o /dev/null; then
  echo "Nginx → Spring API 스모크 테스트 실패: $LOCAL_SMOKE_URL/api" >&2
  restore_last_good || true
  exit 1
fi

TEMP_STATE="$(mktemp)"
{
  printf 'CURRENT_SHA=%s\n' "$RELEASE_SHA"
  printf 'PREVIOUS_SHA=%s\n' "$CURRENT_SHA"
  printf 'CURRENT_EC2_PROFILE=%s\n' "$EC2_PROFILE"
  printf 'CURRENT_RAG_ENABLED=%s\n' "$RAG_ENABLED"
  printf 'CURRENT_RAG_ENGINE=%s\n' "$RAG_ENGINE"
  printf 'CURRENT_HTTPS_ENABLED=%s\n' "$HTTPS_ENABLED"
} > "$TEMP_STATE"
install -m 0600 "$TEMP_STATE" "$STATE_FILE"
rm -f "$TEMP_STATE"

echo "배포 성공: $RELEASE_SHA"
dc ps
