#!/usr/bin/env bash
set -Eeuo pipefail

SWAP_FILE="/swapfile"
SWAP_SIZE_MB="${MOMO_SWAP_SIZE_MB:-1024}"
SWAPPINESS="${MOMO_SWAPINESS:-10}"

if [[ $EUID -ne 0 ]]; then
  echo "sudo로 실행해야 합니다." >&2
  exit 1
fi
if [[ ! "$SWAP_SIZE_MB" =~ ^[0-9]+$ ]] || (( SWAP_SIZE_MB < 512 || SWAP_SIZE_MB > 4096 )); then
  echo "MOMO_SWAP_SIZE_MB는 512~4096 범위여야 합니다." >&2
  exit 1
fi
if [[ ! "$SWAPPINESS" =~ ^[0-9]+$ ]] || (( SWAPPINESS < 1 || SWAPPINESS > 30 )); then
  echo "MOMO_SWAPINESS는 1~30 범위여야 합니다." >&2
  exit 1
fi

CURRENT_SWAP_KB="$(awk '/^SwapTotal:/ {print $2}' /proc/meminfo)"
REQUIRED_SWAP_KB=$((SWAP_SIZE_MB * 1024))
SWAP_FILE_ACTIVE=0
if swapon --noheadings --raw --show=NAME | grep -Fxq "$SWAP_FILE"; then
  SWAP_FILE_ACTIVE=1
fi

if (( CURRENT_SWAP_KB >= REQUIRED_SWAP_KB )); then
  echo "활성 Swap이 충분합니다: ${CURRENT_SWAP_KB} KiB"
  # Persist only the swapfile that actually exists and is active. Do not add a
  # dangling /swapfile entry when the host already uses a swap partition/file elsewhere.
  if [[ "$SWAP_FILE_ACTIVE" == "1" ]] && ! grep -qE '^/swapfile[[:space:]]+none[[:space:]]+swap' /etc/fstab; then
    printf '/swapfile none swap sw 0 0\n' >> /etc/fstab
  fi
else
  if [[ -e "$SWAP_FILE" ]]; then
    echo "$SWAP_FILE이 이미 존재하지만 활성 Swap이 충분하지 않습니다. 수동 확인 전에는 덮어쓰지 않습니다." >&2
    exit 1
  fi
  AVAILABLE_KB="$(df -Pk / | awk 'NR==2 {print $4}')"
  if (( AVAILABLE_KB < REQUIRED_SWAP_KB + 1048576 )); then
    echo "루트 디스크 여유 공간이 부족합니다. Swap 파일 외에 최소 1GiB 여유 공간이 필요합니다." >&2
    exit 1
  fi

  if command -v fallocate >/dev/null 2>&1; then
    fallocate -l "${SWAP_SIZE_MB}M" "$SWAP_FILE"
  else
    dd if=/dev/zero of="$SWAP_FILE" bs=1M count="$SWAP_SIZE_MB" status=progress
  fi
  chmod 0600 "$SWAP_FILE"
  mkswap "$SWAP_FILE"
  swapon "$SWAP_FILE"
  if ! grep -qE '^/swapfile[[:space:]]+none[[:space:]]+swap' /etc/fstab; then
    printf '/swapfile none swap sw 0 0\n' >> /etc/fstab
  fi
fi
cat > /etc/sysctl.d/90-momo-memory.conf <<EOF
vm.swappiness=$SWAPPINESS
vm.vfs_cache_pressure=50
EOF
sysctl --system >/dev/null

echo "Swap 설정 완료"
free -h
