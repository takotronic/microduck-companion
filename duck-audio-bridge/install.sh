#!/usr/bin/env bash
set -euo pipefail

# Auditable installer for microduck-audio-bridge (ONLY run after explicit owner approval!)
# Touches ONLY:
#   - /opt/microduck-audio-bridge/duck_audio_bridge.py
#   - /etc/microduck-audio-bridge/{ca.crt,server.crt,server.key,authorized_clients.json}
#   - /etc/systemd/system/microduck-audio-bridge.service
# Does NOT modify robotd, mediad, btd, duck-gateway, firmware, or bootloader.

if [[ "${EUID}" -ne 0 ]]; then
  echo "Please run as root (sudo ./install.sh)" >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

install -d -m 0755 /opt/microduck-audio-bridge
install -m 0755 "${SCRIPT_DIR}/duck_audio_bridge.py" /opt/microduck-audio-bridge/duck_audio_bridge.py

install -d -m 0750 -o root -g audio /etc/microduck-audio-bridge
for f in ca.crt server.crt server.key authorized_clients.json; do
  if [[ ! -f "${SCRIPT_DIR}/certs/${f}" ]]; then
    echo "Missing ${SCRIPT_DIR}/certs/${f} — generate certs first." >&2
    exit 2
  fi
done
install -m 0644 -o root -g audio "${SCRIPT_DIR}/certs/ca.crt" /etc/microduck-audio-bridge/ca.crt
install -m 0644 -o root -g audio "${SCRIPT_DIR}/certs/server.crt" /etc/microduck-audio-bridge/server.crt
install -m 0640 -o root -g audio "${SCRIPT_DIR}/certs/server.key" /etc/microduck-audio-bridge/server.key
install -m 0644 -o root -g audio "${SCRIPT_DIR}/certs/authorized_clients.json" /etc/microduck-audio-bridge/authorized_clients.json

install -m 0644 "${SCRIPT_DIR}/microduck-audio-bridge.service" /etc/systemd/system/microduck-audio-bridge.service
systemctl daemon-reload
systemctl enable --now microduck-audio-bridge.service
systemctl status --no-pager microduck-audio-bridge.service
