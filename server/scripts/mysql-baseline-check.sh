#!/bin/sh
set -eu

: "${MYSQL_USER:?MYSQL_USER is required}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"

export MYSQL_PWD="$MYSQL_PASSWORD"

mysql_query() {
  mysql --protocol=tcp -h 127.0.0.1 -u"$MYSQL_USER" "$MYSQL_DATABASE" --batch --skip-column-names -e "$1"
}

TABLE_COUNT="$(mysql_query "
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

CORE_COLUMN_COUNT="$(mysql_query "
SELECT COUNT(DISTINCT CONCAT(table_name, '.', column_name))
FROM information_schema.columns
WHERE table_schema = DATABASE()
  AND (
    (table_name = 'users' AND column_name IN ('user_id', 'login_id', 'password_hash', 'nickname'))
    OR
    (table_name = 'reviews' AND column_name IN ('review_id', 'user_id', 'movie_code', 'title', 'content', 'created_at', 'updated_at'))
    OR
    (table_name = 'movies' AND column_name IN ('movie_code', 'title'))
  )
")"

if [ "$CORE_COLUMN_COUNT" != "13" ]; then
  echo "DB baseline 사전검사 실패: users/reviews/movies의 핵심 컬럼 13개가 모두 확인되지 않았습니다." >&2
  echo "다른 스키마나 오래된 데이터베이스일 수 있으므로 baseline을 적용하지 않습니다." >&2
  exit 1
fi

echo "DB baseline 사전검사 통과: MOMO 핵심 테이블과 필수 컬럼 13개 확인"
