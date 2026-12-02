#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "$(realpath "$0")")" && pwd)"
TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TEMP_DIR"' EXIT

cat > "$TEMP_DIR/docker" <<'MOCK_DOCKER'
#!/usr/bin/env bash
set -Eeuo pipefail

case "$1" in
  ps)
    printf '%s\n' "${MOCK_FRONTEND_CID:-}"
    ;;
  inspect)
    format="$3"
    case "$format" in
      *8443/tcp*) printf '%s' "${MOCK_HTTPS_HOST_PORT:-}" ;;
      *8080/tcp*) printf '%s' "${MOCK_HTTP_HOST_PORT:-}" ;;
      *) echo "Unexpected docker inspect format: $format" >&2; exit 2 ;;
    esac
    ;;
  *)
    echo "Unexpected docker command: $*" >&2
    exit 2
    ;;
esac
MOCK_DOCKER
chmod +x "$TEMP_DIR/docker"

export MOMO_DOCKER_CLI="$TEMP_DIR/docker"
source "$SCRIPT_DIR/deploy-helpers.sh"

expect_mode() {
  local expected="$1" actual
  actual="$(momo_detect_live_https_mode)"
  if [[ "$actual" != "$expected" ]]; then
    echo "Expected live HTTPS mode '$expected', got '$actual'." >&2
    exit 1
  fi
}

export MOCK_FRONTEND_CID=frontend-container
export MOCK_HTTPS_HOST_PORT=443
export MOCK_HTTP_HOST_PORT=80
expect_mode true

export MOCK_HTTPS_HOST_PORT=
export MOCK_HTTP_HOST_PORT=8088
expect_mode false

export MOCK_FRONTEND_CID=
if momo_detect_live_https_mode >/dev/null 2>&1; then
  echo "Detection must not guess when no frontend container exists." >&2
  exit 1
fi

echo "Deployment HTTPS-mode detection tests passed."
