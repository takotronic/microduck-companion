# Microduck Audio-Only LAN Bridge (`duck-audio-bridge`)

## Warum diese Komponente vorbereitet wurde

In Pollen Microduck `v0.25.1` liefert `mediad` über WebRTC den H.264-Kamerastream und den `control`-DataChannel, aber noch kein bidirektionales Audio (`pollen-robotics/microduck#215`). Das offizielle `duckctl record` nutzt daher temporäres WLAN-SSH + `arecord`. Eine offene SSH-Sitzung übersteht jedoch keinen Neustart der Ente und ermöglicht keinen eigenständigen Android-Alltagsbetrieb ohne Laptop.

Diese minimale Komponente schließt genau diese Lücke für **beide Hosts (Windows und Pixel)**, ohne eine Fernshell oder Motorsteuerung zu öffnen.

## Betroffene Dateien (nur nach ausdrücklicher Benutzerfreigabe)

1. `/opt/microduck-audio-bridge/duck_audio_bridge.py` (nur Audio-Transport, reine Python-3-Standardbibliothek)
2. `/etc/microduck-audio-bridge/{ca.crt,server.crt,server.key,authorized_clients.json}` (TLS 1.3 mTLS-Zertifikate + widerrufbare Client-Fingerprints)
3. `/etc/systemd/system/microduck-audio-bridge.service` (unprivilegierter Dienst unter `User=microduck`, `Group=audio`, `NoNewPrivileges=true`, `ProtectSystem=strict`)

## Was NICHT verändert wird

- Keine Änderung an `robotd`, `mediad`, `btd`, `duck-gateway`, Firmware, Bootloader oder Yocto-Image.
- Keine Fernshell, kein Dateizugriff, keine Motor- oder Systembefehle.
- Kein Cloud-Dienst, keine eigene Kryptografie (reines TLS 1.3 mTLS).

## Risiken & Alternativen

- **Risiko:** Bei einem vollständigen OTA-Image-Reset durch Pollen Robotics könnte `/opt` oder `/etc/systemd/system` bereinigt werden (kein Brick-Risiko; Bridge lässt sich jederzeit neu installieren oder entfernen). Bei gleichzeitigem `robot.sound`-Quaken teilen sich ALSA `aplay` und `robotd` den Soundtreiber; wir prüfen vorher per `aplay -l` und `amixer` konfliktfreies Mixing (`dmix`/`default`).
- **Alternative ohne Autostartdienst:** Temporärer Betrieb über das 30-Minuten-SSH-Fenster (`tools/audio_probe.py`), jedoch nicht kaltstartfähig ohne Laptop/Entwicklerhandgriff.
- **Alternative in Zukunft:** Sobald Pollen Robotics bidirektionales WebRTC-Audio in `mediad` nachliefert (`#215`), wird `duck-audio-bridge` per `sudo ./uninstall.sh` rückstandsfrei entfernt.

## Vollständiger Rückbau

```bash
sudo /opt/microduck-audio-bridge/uninstall.sh   # bzw. sudo ./uninstall.sh
```
Entfernt Dienst, Binärdatei und Zertifikate vollständig. Originale Pollen-App und Gamepad bleiben jederzeit unberührt.
