#!/bin/sh
# 비밀번호를 명령 인자/로그에 출력하지 않고 앱 계정으로만 읽기 전용 조회합니다.
set -eu
export MYSQL_PWD="$MYSQL_PASSWORD"
result=$(mysql --protocol=TCP --connect-timeout=3 -h 127.0.0.1 \
    -u "$MYSQL_USER" --database="$MYSQL_DATABASE" --batch --skip-column-names \
    -e "SELECT COUNT(*) FROM information_schema.tables
        WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
          AND table_name IN ('api_call_budget','comments','comment_reactions',
          'user_favorite_movies','movies','movie_cache','movie_catalog_sync_state',
          'movie_external_id_mappings','movie_poster_cache','movie_ratings',
          'refresh_token','reviews','review_reactions','users');" 2>/dev/null) || exit 1
# 현재 JPA @Table 14개 기준입니다. 컬럼/타입 검사는 Backend validate가 담당합니다.
[ "$result" = "14" ]
