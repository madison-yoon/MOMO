#!/bin/sh
set -eu

: "${MYSQL_USER:?MYSQL_USER is required}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"

export MYSQL_PWD="$MYSQL_PASSWORD"

mysql_query() {
  mysql --protocol=tcp -h 127.0.0.1 -u"$MYSQL_USER" "$MYSQL_DATABASE" --batch --skip-column-names -e "$1"
}

assert_schema() {
  label="$1"
  query="$2"
  actual="$(mysql_query "$query")"
  if [ "$actual" != "1" ]; then
    echo "필수 DB 스키마 불일치: $label" >&2
    exit 1
  fi
  echo "DB 스키마 확인: $label"
}

assert_schema "users.provider" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'users'
  AND column_name = 'provider' AND column_type = 'varchar(20)'
  AND is_nullable = 'NO'
"

assert_schema "users.provider_id" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'users'
  AND column_name = 'provider_id' AND column_type = 'varchar(255)'
  AND is_nullable = 'YES' AND collation_name = 'utf8mb4_bin'
"

assert_schema "users.email" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'users'
  AND column_name = 'email' AND column_type = 'varchar(254)'
  AND is_nullable = 'YES'
"

assert_schema "users.uk_users_provider_identity" "
SELECT IF(COUNT(*) = 2
          AND GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') = 'provider,provider_id'
          AND MAX(non_unique) = 0, 1, 0)
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'users'
  AND index_name = 'uk_users_provider_identity'
"

assert_schema "reviews.index_status" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'reviews'
  AND column_name = 'index_status' AND column_type = 'varchar(20)'
  AND is_nullable = 'NO' AND column_default = 'INDEXING'
"

assert_schema "reviews.index_error" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'reviews'
  AND column_name = 'index_error' AND column_type = 'varchar(500)'
  AND is_nullable = 'YES'
"

assert_schema "reviews.indexed_at" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'reviews'
  AND column_name = 'indexed_at' AND column_type = 'datetime(6)'
  AND is_nullable = 'YES'
"

assert_schema "movies.row_version" "
SELECT IF(COUNT(*) = 1, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'movies'
  AND column_name = 'row_version' AND column_type = 'bigint'
  AND is_nullable = 'NO' AND column_default = '0'
"

echo "DB 필수 스키마 검증 통과"
