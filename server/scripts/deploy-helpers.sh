#!/usr/bin/env bash
# Helpers shared by the deployment script and its focused unit tests.

# Infer the currently deployed transport from the live Compose frontend
# container. The persisted deploy state can be stale after a manual HTTPS
# change, so its flag must not override an observable 443 port binding.
momo_detect_live_https_mode() {
  local docker_cli="${MOMO_DOCKER_CLI:-docker}"
  local frontend_cid https_host_port http_host_port

  frontend_cid="$("$docker_cli" ps -aq \
    --filter 'label=com.docker.compose.project=momo' \
    --filter 'label=com.docker.compose.service=frontend' | sed -n '1p')"
  [[ -n "$frontend_cid" ]] || return 1

  https_host_port="$("$docker_cli" inspect --format \
    '{{with index .HostConfig.PortBindings "8443/tcp"}}{{range .}}{{.HostPort}}{{end}}{{end}}' \
    "$frontend_cid")"
  if [[ "$https_host_port" == "443" ]]; then
    printf 'true'
    return 0
  fi

  http_host_port="$("$docker_cli" inspect --format \
    '{{with index .HostConfig.PortBindings "8080/tcp"}}{{range .}}{{.HostPort}}{{end}}{{end}}' \
    "$frontend_cid")"
  if [[ -n "$http_host_port" ]]; then
    printf 'false'
    return 0
  fi

  # Do not guess when no supported published port can be observed.
  return 1
}
