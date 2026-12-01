#!/bin/sh
set -eu

: "${MYSQL_USER:?MYSQL_USER is required}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"
: "${MOMO_EXPECTED_DATABASE:?Explicit expected database is required}"
case "$MYSQL_DATABASE" in
  ''|*[!a-zA-Z0-9_]*) echo "잘못된 DB 식별자입니다." >&2; exit 1 ;;
esac

if [ "$MYSQL_DATABASE" != "$MOMO_EXPECTED_DATABASE" ]; then
  echo "신규 DB 사전검사 실패: 지정 DB와 MySQL 서비스의 DB가 다릅니다." >&2
  exit 1
fi

export MYSQL_PWD="$MYSQL_PASSWORD"
# Views, routines and events also make a schema non-empty. History/partial DDL
# must fail closed; this script never deletes objects, repairs or baselines.
EMPTY="$(mysql --protocol=tcp -h 127.0.0.1 -u"$MYSQL_USER" "$MYSQL_DATABASE" --batch --skip-column-names -e "
SELECT IF(DATABASE() = '$MYSQL_DATABASE'
  AND (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()) = 0
  AND (SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = DATABASE()) = 0
  AND (SELECT COUNT(*) FROM information_schema.events WHERE event_schema = DATABASE()) = 0,
  1, 0)
")"
if [ "$EMPTY" != "1" ]; then
  echo "신규 DB 사전검사 실패: 완전히 빈 스키마만 허용합니다. 기존/부분 초기화 DB는 변경하지 않습니다." >&2
  exit 1
fi
echo "신규 DB 사전검사 통과: 지정 스키마가 비어 있습니다. B+V Migration을 실행할 수 있습니다."
