#!/bin/sh
set -eu

: "${MYSQL_USER:?MYSQL_USER is required}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"

export MYSQL_PWD="$MYSQL_PASSWORD"
TABLE_COUNT="$(mysql --protocol=tcp -h 127.0.0.1 -u"$MYSQL_USER" "$MYSQL_DATABASE" --batch --skip-column-names -e "
SELECT COUNT(*)
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_type = 'BASE TABLE'
  AND table_name IN ('users', 'reviews', 'movies')
")"

if [ "$TABLE_COUNT" != "3" ]; then
  echo "DB baseline 사전검사 실패: 기존 MOMO의 users, reviews, movies 테이블이 모두 필요합니다." >&2
  echo "기존 momo_db 덤프를 복원한 뒤 다시 배포하세요. 빈 DB를 자동 생성하거나 데이터 손실 위험이 있는 baseline은 수행하지 않습니다." >&2
  exit 1
fi

echo "DB baseline 사전검사 통과: 기존 MOMO 핵심 테이블 3개 확인"
