#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "사용법: bash server/scripts/render-https-config.sh <도메인>" >&2
  exit 2
fi

DOMAIN="$1"
if [[ ! "$DOMAIN" =~ ^[A-Za-z0-9.-]+$ ]]; then
  echo "잘못된 도메인 형식입니다." >&2
  exit 2
fi

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TEMPLATE="$APP_DIR/nginx/https.conf.template"
OUTPUT="$APP_DIR/nginx/https.conf"
TEMP_FILE="$(mktemp)"

if [[ ! -f "$TEMPLATE" ]]; then
  echo "HTTPS 템플릿을 찾을 수 없습니다: $TEMPLATE" >&2
  exit 1
fi

sed "s/__MOMO_DOMAIN__/$DOMAIN/g" "$TEMPLATE" > "$TEMP_FILE"
if grep -q "__MOMO_DOMAIN__" "$TEMP_FILE"; then
  rm -f "$TEMP_FILE"
  echo "도메인 치환에 실패했습니다." >&2
  exit 1
fi

install -m 0644 "$TEMP_FILE" "$OUTPUT"
rm -f "$TEMP_FILE"
echo "생성 완료: $OUTPUT"
echo "루트 .env에 NGINX_CONFIG_FILE=./nginx/https.conf, MOMO_HTTPS_ENABLED=true를 설정하세요."
