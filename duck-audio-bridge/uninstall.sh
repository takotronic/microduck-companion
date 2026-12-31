#!/usr/bin/env bash
set -euo pipefail

# Complete rollback & removal of microduck-audio-bridge.
# Restores system to exact pre-install state without touching Pollen services.

if [[ "${EUID}" -ne 0 ]]; then
  echo "Please run as root (sudo ./uninstall.sh)" >&2
  exit 1
fi

systemctl disable --now microduck-audio-bridge.service 2>/dev/null || true
rm -f /etc/systemd/system/microduck-audio-bridge.service
systemctl daemon-reload
rm -rf /opt/microduck-audio-bridge
rm -rf /etc/microduck-audio-bridge
echo "microduck-audio-bridge completely removed. Pollen services untouched."
