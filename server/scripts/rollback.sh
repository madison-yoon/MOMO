#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
STATE_FILE="$SCRIPT_DIR/.deploy-state"

if [[ ! -f "$STATE_FILE" ]]; then
  echo "배포 상태 파일이 없습니다. 롤백할 수 없습니다." >&2
  exit 1
fi

PREVIOUS_SHA="$(sed -n 's/^PREVIOUS_SHA=//p' "$STATE_FILE" | head -n1)"
if [[ ! "$PREVIOUS_SHA" =~ ^[0-9a-f]{40}$ ]]; then
  echo "이전 성공 커밋 SHA가 없습니다. 최소 두 번의 정상 배포가 필요합니다." >&2
  exit 1
fi

exec bash "$SCRIPT_DIR/deploy.sh" "$PREVIOUS_SHA"
