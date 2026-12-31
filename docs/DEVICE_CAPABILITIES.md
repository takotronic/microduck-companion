# Gerätefähigkeiten & Kompatibilitätsmatrix – Microduck v3.0.0

Dieses Dokument zeigt transparent und faktenbasiert, **welche Funktionen die Microduck über welchen Kommunikationskanal unterstützt**, wann **kein SSH** nötig ist, welche Funktionen **rein lokal in der App** laufen und wo genau eine temporäre **SSH-/`robotctl`-Konfiguration** erforderlich ist.

---

## 1. Übersicht der Kommunikationskanäle

Die Microduck-Firmware und die Companion-Apps nutzen vier klar getrennte Ebenen:

| Kanal / Ebene | Port / Medium | Protokoll & Absicherung | Typische Aufgaben | SSH erforderlich? |
|---|---|---|---|---|
| **1. Native RPC-Lane (`btd`)** | TCP `9444` (LAN) bzw. BLE GATT | JSON-RPC über **Noise `NNpsk0`** (gebunden an Setup-Code `md1:<robot_id>:<64hex>`) | Steuerung, Modi, Lautstärke, Skills, Policy-Verwaltung, Controller-Bindings, Detektor-Status, Telemetrie | **Nein** |
| **2. Medien- & Echtzeitkanal (`duck-gateway` / `mediad`)** | TCP `9443` (LAN) | Noise-authentifiziertes Gateway → **WebRTC H.264-Video** + **`control`-DataChannel** | Live-Kamerabild, latenzarme Echtzeit-Teleop/Telemetrie (`robot.state.follow`) | **Nein** |
| **3. Optionale Audio-Brücke (`duck-audio-bridge-rs`)** | TCP `9446` (LAN) | Bidirektionales PCM-Audio über **Noise `NNpsk0`** (Zero-Dependency ARM64-Binary im flüchtigen `/run`) | Zugriff auf eingebautes PDM-Mikrofon und RK809-Lautsprecher der Ente | Nur einmalig beim temporären Starten (reversibel, 0 Rootfs-Schreibvorgänge) |
| **4. App-lokale Funktionen** | Android / Windows Host | Lokale Verarbeitung (ML Kit, OpenCV, ONNX Runtime, SQLite, Keystore/DPAPI) | Biometriefreie Gesichts-Kopfverfolgung, lokale ONNX-Validierung, Ablaufeditor, Controller-Profile & Backups, Multi-Duck-Registry | **Nein** (100 % lokal) |
| **5. Firmware-Konfiguration (`robotd.toml` / `robotctl`)** | TCP `22` (SSH, nur im 30-Minuten-Fenster nach 5 s RESET) | SSH mit TOFU-SHA-256-Prüfung, atomare Konfigurationsänderungen über `robotctl configure` | Dauerhafte Daemon-Parameter in `robotd.toml` (`[follow]`, `policy.allow_community`, `[pad_imu_head_control]`, `[pad_drive]`, `[idle]`, `[media]`) | **Ja** (expliziter Nutzer-Handgriff) |

---

## 2. Vollständige Funktions- und Kompatibilitätsmatrix

### A. Native JSON-RPC-Funktionen auf Port `9444` (`btd`) – ohne SSH

Alle nachfolgenden Funktionen sind in `duck-ipc-proto` verifiziert und laufen direkt über den verschlüsselten Noise-`NNpsk0`-Kanal:

| Funktionsbereich | Verifizierte JSON-RPC-Methoden | Beschreibung & Besonderheiten | Offline- / Fallback-Verhalten |
|---|---|---|---|
| **Bewegung & Grundsteuerung** | `robot.enable`, `robot.move`, `robot.head`, `robot.mouth`, `robot.stop`, `robot.rest`, `robot.shutdown` | `robot.enable` erwartet strikt `{"on": bool, "toggle": bool}` (`deny_unknown_fields`). `robot.head` nutzt `head_pitch < 0` für Schnabel hoch. `robot.rest` setzt die Ente ab und startet Servos neu (löst Motor-Überlast). | Deterministischer Simulator-Adapter (`is_simulated=true`) |
| **Fahrmodus & Licht** | `robot.mode`, `robot.setMode`, `robot.flashlight` | Wechsel zwischen `walk` (Füße) und `roller` (Rollen); Gesichts-LED umschalten. | Live-Zustandsanzeige |
| **Audio & Lautstärke** | `robot.volume`, `robot.setVolume`, `robot.sound` | Hardware-Lautstärke (`0–100 %`) und eingebaute Entenlaute (`quack`, `inquire`, `chirp` usw.). | Live-Regelung (schreibt erst beim Loslassen des Sliders) |
| **Spielmodi & Autonomie** | `robot.autonomous`, `robot.laserTrack`, `robot.theremin`, `robot.soccer` | Aktivierung der eingebauten Modi. Autonome Bewegungsmodi erfordern Sicherheitsbestätigung und freien Boden. | Gegenseitiger Ausschluss & 1-Tap-Stopp |
| **Dynamische Skill-Verwaltung** | `robot.skills`, `robot.do`, `robot.setSkill`, `robot.removeSkill`, `robot.modelApi` | Liefert `skills[]` + `built_in[]`, führt Skills mit optionalem `command: [x, y, z]` aus, registriert/entfernt Skills und fragt die Firmware-`model_api` (`1`, `2` oder `3`) ab. | Lokaler Registry-Cache + Haltungs-/Range-Prüfung vor Versand |
| **Policy-Hub & Installation** | `policy.search`, `policy.fetch`, `policy.check`, `policy.install` | Suchen, Laden, Prüfen und Installieren von Policies direkt über `updaterd` (ergänzt durch direkte HF-Hub-API-Abfrage in der App). | Lokaler Katalog-Cache |
| **Controller-Verwaltung (`padd`)** | `pad.status`, `pad.pair`, `pad.forget`, `pad.bindings`, `pad.bind` | Koppeln/Entkoppeln von Bluetooth-Gamepads sowie Lesen und Umbelegen der 6 freien Aktionstasten (`a`, `b`, `x`, `y`, `lb`, `rb`). | Lokale Controller-Profile mit Backup & Rollback |
| **Detektoren** | `detector.check`, `detector.install` | Prüft und installiert On-Robot-Erkennungsmodelle (z. B. Person / Ente) für native Verfolgungsfunktionen. | Klare Anzeige fehlender Detektoren in UI & Diagnose |
| **Telemetrie-Abo** | `robot.subscribe` → `robot.state.follow` | Liefert u. a. `camera`, `target`, `target_m`, `stop_m`, `clipped`, `age_ms`, `seen` für das Live-Overlay. | Altersprüfung (`age_ms`) gegen veraltete Zustände |

---

### B. WebRTC-Medienkanal & `control`-DataChannel auf Port `9443` (`mediad`)

| Funktion | Mechanismus | Beschreibung & Einschränkungen |
|---|---|---|
| **Live-Kamerabild** | WebRTC H.264-Videostream (`9443`) | Liefert das Live-Kamerabild der Ente an Android und Windows (Auflösung konfigurierbar über `media.quality`, Standard `720p30`). |
| **`control`-DataChannel** | WebRTC DataChannel (`9443`) | Latenzarmer Kanal für kontinuierliche Teleop- und Telemetriedaten parallel zum Videostream. |
| **Audio über `mediad`?** | **Nicht in Pollen `v0.25.1` enthalten** | `mediad` überträgt derzeit ausschließlich Video und den `control`-DataChannel. Für Mikrofon und Sprachausgabe über die Ente stellt diese Suite die optionale, reversible Rust-Audio-Brücke auf Port `9446` bereit. |

---

### C. App-lokale Funktionen (ohne Firmware-Änderung, ohne SSH)

Diese Funktionen laufen vollständig auf Android und Windows und nutzen lediglich Standard-RPCs (wie `robot.head`, `robot.do`, `robot.mouth`) sowie das WebRTC-Kamerabild:

| Funktion | Plattform | Arbeitsweise & Datenschutz |
|---|---|---|
| **Präzise Gesichts-Kopfverfolgung (ohne Biometrie!)** | Android (ML Kit) & Windows (OpenCV) | Erkennt ausschließlich Gesichts-Positionen (Bounding-Box im flüchtigen RAM, **keine** Identitäts-Embeddings, keine Speicherung von Fotos) und steuert weich über `robot.head` nach. Konfigurierbare Parameter (`app_local`): Glättung (`0,10–0,85`), Totzone (`2–18 %`), max. Kopfgeschwindigkeit (`0,20–1,40 rad/s`), natürliche Blickpausen und strikt `walk = false`. |
| **Optionale Personen-Erkennung (Opt-In)** | Android & Windows (SFace-128D ONNX) | Nur wenn explizit aktiviert; Rohbilder werden unmittelbar im RAM verworfen. Strikte Trennung vom biometriefreien Blicktracking. |
| **Lokale ONNX-Validierung & Smoke-Test** | Android (`onnxruntime-android`) & Windows (`onnxruntime`) | Prüft eigene oder heruntergeladene `.onnx`-Policies *vor* der Übertragung auf Tensor-Typen (`float32`), Shapes (`61→14` vs. `65→15`), NaN/Inf-Freiheit und nicht-triviale Ausgaben. |
| **Visueller Ablaufeditor (Custom Routines)** | Android & Windows | Verkettet sichere Standard-Kommandos (Kopf, Schnabel, Entenlaute, Pausen, eingebaute Skills) lokal zu benannten Tricks – ganz ohne RL-Training. |
| **Multi-Duck-Registry & Controller-Profile** | Android & Windows | Speichert mehrere Enten-Profile sowie benannte Controller-Tastenbelegungen inkl. Backup und 1-Klick-Rollback. |
| **Offline-Hilfe & 5-Schritte-Onboarding** | Android & Windows | Interaktive Vektor-Controllerillustration, 14 Kurzanleitungen, 3-Port-Diagnose und Offline-QR-Scanner. |

---

### D. `robotd.toml`-Parameter über temporäres SSH (`robotctl configure`)

Einige tieferliegende Firmware-Einstellungen liegen in `robotd.toml` auf der Microduck und sind in der aktuellen Firmware nicht als direkte Port-`9444`-RPCs freigeschaltet. Die Companion-Apps behandeln diese Parameter **vollständig transparent**:

- Ohne aktive SSH-Sitzung zeigt die App den ehrlichen Status sowie das exakt passende, kopierbare `sudo robotctl`-Kommando an.
- Mit explizit aktiviertem 30-Minuten-SSH-Fenster (physische `RESET`-Taste an der Ente 5 Sekunden gedrückt halten) liest die App den Ist-Zustand via `robotctl configure --list --json` und schreibt Änderungen atomar und validiert.

| Bereich in `robotd.toml` | Parameter-Schlüssel | Standard | Live oder Neustart? | Hinweis |
|---|---|---|---|---|
| **`[follow]`** | `follow.enabled`, `follow.target` (`person`/`duck`/`any`), `follow.head`, `follow.walk` (Sicherheitsbestätigung!), `follow.person_stop_m` (`0,20–1,20 m`), `follow.max_range_m` (`0,8–5,0 m`), `follow.memory_ms` (`300–5000 ms`), `follow.search_hz` (`0,5–5,0 Hz`), `follow.track_hz` (`2,0–12,0 Hz`) | `enabled=false`, `walk=false`, `stop_m=0,30`, `max_range=3,0` | Live (`live_apply: true`) | Benötigt installierten Detektor (`detector.check` / `person`). |
| **`[policy]`** | `policy.allow_community` | `false` | Live (`live_apply: true`) | **Sicherheitsbestätigung nötig.** Erlaubt `updaterd` das Laden von Community-Policies außerhalb von `pollen-robotics`. |
| **`[pad_imu_head_control]`** | `pad_imu_head_control.enabled`, `pad_imu_head_control.gain` (`0,3–2,0×`) | `enabled=false`, `gain=1,0` | Live (`live_apply: true`) | Steuert den Kopf im Modus *Gehen + Kopf* durch Neigen des Switch Pro Controllers. |
| **`[pad_drive]`** | `pad_drive.vx_max` (`0,10–0,35 m/s`), `pad_drive.vyaw_max` (`0,30–1,20 rad/s`) | `vx_max=0,28`, `vyaw_max=0,85` | Live (`live_apply: true`) | Begrenzt maximale Geh- und Drehgeschwindigkeit. |
| **`[idle]`** | `idle.enabled` | `true` | Neustart `robotd` erforderlich | Natürliches Umsehen, Atmen und Gähnen nach 2 s Leerlauf. |
| **`[media]`** | `media.quality` (`360p30`, `720p15`, `720p30`, `1080p30`) | `720p30` | Neustart `mediad` erforderlich | Videoauflösung und Bildrate des WebRTC-Streams. |

---

## 3. Unterschied zwischen `duckctl` und `robotctl`

In der Pollen-Robotics-Welt existieren zwei Kommandozeilen-Werkzeuge mit klar unterschiedlichen Rollen. Eine Verwechslung führt häufig zu Fehlbedienungen:

| Merkmal | `duckctl` (Host-Werkzeug) | `robotctl` (On-Robot-Werkzeug) |
|---|---|---|
| **Wo läuft es?** | Auf dem **PC / Laptop** (z. B. `tools/bin/duckctl.exe` unter Windows). Wird **niemals** auf der Microduck installiert. | **Direkt auf der Microduck** (Linux ARM64), Aufruf per SSH-Sitzung. |
| **Transportweg** | Verbindet sich drahtlos per **BLE GATT** (und ggf. LAN-Gateway) mit der Ente und spricht JSON-RPC. | Spricht lokal über System-IPC/Sockets direkt mit `robotd`, `padd`, `updaterd` und lokalen Konfigurationsdateien. |
| **Authentifizierung** | Pairing-PIN (`--pin`, Standard `000000` oder gerätespezifische PIN) bzw. Setup-Code (`setup-code`). | Lokale Benutzer-/Root-Rechte auf dem Roboter (`sudo robotctl ...` für schreibende Konfigurationsänderungen). |
| **Typische Befehle** | `duckctl scan`, `duckctl ip`, `duckctl info`, `duckctl status`, `duckctl health`, `duckctl quack`, `duckctl do <skill>`, `duckctl policy list/search/fetch/skill/unskill`, `duckctl pad bindings/bind/reset`, `duckctl ssh`, `duckctl scp`, `duckctl call <method>` | `robotctl configure --list --json`, `sudo robotctl configure ...`, `robotctl system pin`, `robotctl robot do <skill>`, `robotctl policy add ...` |
| **Kann `robotd.toml` direkt bearbeiten?** | **Nein** (nur RPC-Methoden, die über `btd` freigegeben sind; für Shell-Zugriff öffnet `duckctl ssh` eine Sitzung). | **Ja** (offizieller, atomarer Konfigurationspfad für `robotd.toml`). |
| **Rolle in Microduck Companion v3.0.0** | Optionales Fallback-/Diagnose-Werkzeug auf Windows; die Apps sprechen JSON-RPC auf Port `9444` nativ über Noise `NNpsk0` ohne `duckctl`-Abhängigkeit. | Wird vom optionalen, nutzerbestätigten SSH-Konfigurationskanal verwendet, um `robotd.toml`-Einstellungen sicher und validiert zu lesen und zu schreiben. |
