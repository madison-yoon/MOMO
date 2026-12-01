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

assert_schema "chat_messages persistence" "
SELECT IF(COUNT(*) = 8, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'chat_messages'
  AND column_name IN ('message_id', 'user_id', 'nickname', 'profile_image_available', 'content', 'created_at', 'message_type', 'image_id')
"

assert_schema "chat_images persistence" "
SELECT IF(COUNT(*) = 7, 1, 0)
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'chat_images'
  AND column_name IN ('image_id', 'owner_id', 'file_name', 'content_type', 'created_at', 'attached', 'deletion_pending')
"

assert_schema "chat_messages retention indexes" "
SELECT IF(COUNT(DISTINCT index_name) = 2, 1, 0)
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'chat_messages'
  AND index_name IN ('ix_chat_messages_user_message', 'ix_chat_messages_created_message')
"

assert_schema "chat_images owner and retry indexes" "
SELECT IF(COUNT(DISTINCT index_name) = 2, 1, 0)
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'chat_images'
  AND index_name IN ('ix_chat_images_owner_created', 'ix_chat_images_pending_deletion')
"

assert_schema "chat_images unique file name" "
SELECT IF(COUNT(*) = 1 AND MAX(non_unique) = 0 AND MAX(column_name) = 'file_name', 1, 0)
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'chat_images'
  AND index_name = 'uk_chat_images_file_name'
"

assert_schema "chat ownership cascade foreign keys" "
SELECT IF(COUNT(DISTINCT CONCAT(table_name, ':', constraint_name)) = 2, 1, 0)
FROM information_schema.referential_constraints
WHERE constraint_schema = DATABASE()
  AND delete_rule = 'CASCADE'
  AND (
    (table_name = 'chat_messages' AND constraint_name = 'fk_chat_messages_user')
    OR
    (table_name = 'chat_images' AND constraint_name = 'fk_chat_images_owner')
  )
"

echo "DB 필수 스키마 검증 통과"
