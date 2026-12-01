#!/bin/sh
set -eu

: "${MYSQL_USER:?MYSQL_USER is required}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"

export MYSQL_PWD="$MYSQL_PASSWORD"
mysqladmin ping -h 127.0.0.1 -u"$MYSQL_USER" --silent >/dev/null
mysql -h 127.0.0.1 -u"$MYSQL_USER" "$MYSQL_DATABASE" -Nse 'SELECT 1' >/dev/null
