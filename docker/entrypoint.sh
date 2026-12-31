#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

DATA="${IDROID_DATA:-/data}"
DEVICE="${IDROID_DEVICE:-iPhone14,7}"
FW_DIR="$DATA/firmware"
ROOT_DIR="$DATA/root"
PANEL_PORT="${IDROID_PANEL_PORT:-27042}"
WEB_PORT="${IDROID_WEB_PORT:-8080}"
REFRESH="${IDROID_REFRESH:-60}"

mkdir -p "$FW_DIR"

if [ ! -f "$ROOT_DIR/.system-volume" ] || [ ! -f "$ROOT_DIR/private/var/.data-volume" ]; then
  echo "[idroid] rootfs not initialized in $ROOT_DIR (device=$DEVICE)"
  LOCAL_IPSW="$(find "$FW_DIR" -maxdepth 1 -name '*.ipsw' | head -n 1 || true)"
  KEEP_FLAG=()
  if [ "${IDROID_KEEP_FIRMWARE:-0}" = "1" ]; then
    KEEP_FLAG=(-keep)
  fi
  if [ -n "$LOCAL_IPSW" ]; then
    echo "[idroid] installing from local IPSW: $LOCAL_IPSW"
    fwprep install -local-ipsw -firmware "$FW_DIR" -root "$ROOT_DIR" -ikernel /usr/local/bin/ikernel -device "$DEVICE" "${KEEP_FLAG[@]}" < "$LOCAL_IPSW"
  else
    python3 /opt/idroid/docker/fetch-firmware.py --device "$DEVICE" --out "$FW_DIR"
    echo "[idroid] preparing iOS rootfs with fwprep install..."
    fwprep install -firmware "$FW_DIR" -root "$ROOT_DIR" -ikernel /usr/local/bin/ikernel -device "$DEVICE" "${KEEP_FLAG[@]}"
  fi
fi

# Install optional guest components if mounted under /opt/idroid/guest
REFRESH_JOBS=0
if [ -f /opt/idroid/guest/idroid-dns ]; then
  mkdir -p "$ROOT_DIR/usr/libexec"
  cp -f /opt/idroid/guest/idroid-dns "$ROOT_DIR/usr/libexec/idroid-dns"
  chmod 755 "$ROOT_DIR/usr/libexec/idroid-dns"
  REFRESH_JOBS=1
fi

if [ -f /opt/idroid/guest/idroid-installd ]; then
  mkdir -p "$ROOT_DIR/usr/libexec"
  cp -f /opt/idroid/guest/idroid-installd "$ROOT_DIR/usr/libexec/idroid-installd"
  chmod 755 "$ROOT_DIR/usr/libexec/idroid-installd"
  REFRESH_JOBS=1
fi

if [ -f /opt/idroid/guest/iDroidAudio.driver/iDroidAudio ] && [ -f /opt/idroid/guest/iDroidAudio.driver/Info.plist ]; then
  HAL_DIR="$ROOT_DIR/Library/Audio/Plug-Ins/HAL/iDroidAudio.driver"
  mkdir -p "$HAL_DIR"
  cp -f /opt/idroid/guest/iDroidAudio.driver/iDroidAudio "$HAL_DIR/iDroidAudio"
  cp -f /opt/idroid/guest/iDroidAudio.driver/Info.plist "$HAL_DIR/Info.plist"
  chmod 755 "$HAL_DIR/iDroidAudio"
  chmod 644 "$HAL_DIR/Info.plist"
fi

if [ "$REFRESH_JOBS" = "1" ]; then
  fwprep job -root "$ROOT_DIR" >/dev/null || true
fi

if [ "$WEB_PORT" != "0" ]; then
  # The panel has two implementations: the Rust one (/usr/local/bin/web-panel) and the
  # Python one it replaced (/opt/idroid/docker/web-panel.py). Both speak the same panel
  # protocol (FRAME records from ikernel) and the same HTTP API to the viewer, so the
  # choice is a runtime switch, not a rebuild: IDROID_WEB_PANEL_IMPL=rust|python|auto.
  PANEL_IMPL="${IDROID_WEB_PANEL_IMPL:-auto}"
  case "$PANEL_IMPL" in
    auto)
      if [ -x /usr/local/bin/web-panel ]; then PANEL_IMPL=rust; else PANEL_IMPL=python; fi
      ;;
    rust)
      [ -x /usr/local/bin/web-panel ] || { echo "[idroid] web-panel: the Rust panel is not in this image" >&2; exit 1; }
      ;;
    python)
      [ -f /opt/idroid/docker/web-panel.py ] || { echo "[idroid] web-panel: web-panel.py is not in this image" >&2; exit 1; }
      ;;
    *)
      echo "[idroid] web-panel: IDROID_WEB_PANEL_IMPL=$PANEL_IMPL is not rust, python or auto" >&2
      exit 1
      ;;
  esac
  if [ "$PANEL_IMPL" = "python" ]; then
    # Kept for a rollback, not for new installs: the Python panel has no viewer limit,
    # no graceful shutdown and no /api/metrics.
    echo "[idroid] web-panel: running the Python fallback (the Rust panel is the default)"
    python3 /opt/idroid/docker/web-panel.py \
      --panel-host 127.0.0.1 \
      --panel-port "$PANEL_PORT" \
      --listen-host 0.0.0.0 \
      --listen-port "$WEB_PORT" &
  else
    /usr/local/bin/web-panel \
      --panel-host 127.0.0.1 \
      --panel-port "$PANEL_PORT" \
      --listen-host 0.0.0.0 \
      --listen-port "$WEB_PORT" &
  fi
fi

if [ "$#" -gt 0 ]; then
  exec ikernel --root "$ROOT_DIR" --panel-port "$PANEL_PORT" --refresh "$REFRESH" "$@"
fi

# shellcheck disable=SC2086
exec ikernel --root "$ROOT_DIR" --panel-port "$PANEL_PORT" --refresh "$REFRESH" ${IDROID_ARGS:-} /sbin/launchd
