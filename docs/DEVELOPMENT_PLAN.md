# Microduck v3.0.0 – Integrierter Entwicklungsplan

Stand: **30.12.2026** · Ausgangsstand gesichert unter Git-Tag `backup-pre-v3-20261230` (Basis `v2.1.0`, Commit `ef61558`).

## 1. Bestandsaufnahme (Phase 1)

### Vorhandene funktionierende Basis (vollständig erhalten!)
- **Android (`org.microduck.companion`, Jetpack Compose, Kotlin, LiteRT-LM 0.21.0, ONNX Runtime, ML Kit):**
  - Noise `NNpsk0` WLAN-Steuerung (`9444`), WebRTC H.264 Live-Kamera + `control` DataChannel (`9443`), optionale Zero-Dependency-Rust-Audio-Brücke (`9446` + 1-Klick-SSH-Assistent), 8-Anbieter-KI-Hub mit Split-Audio/Vision, Gemini Live 1 mit 8 nativen Roboter-Tools, SFace-128D Gesichtserkennung, Atari-Joystick, 5-Schritte-Onboarding, Offline-QR-Scanner, SQLite-Gedächtnis & verschlüsselter `.mduck`-Sync.
- **Windows (`windows/microduck/`, Python 3.11 + Web UI + DPAPI Vault):**
  - Noise `NNpsk0` Client, mDNS + `/24` LAN Discovery, Webcam QR-Scanner, 1-Klick-SSH-Audio-Assistent, 8-Anbieter-KI-Hub mit Split-Audio/Vision, Gedächtnis/Spiele/Sync.
- **Host-Hardware (verifiziert):**
  - Windows ARM64 (`NT 10.0.28000.0`) mit **NVIDIA RTX Spark N1X (6144-Core Blackwell GPU)** + NVIDIA NPU; Python `3.11.16` mit `onnxruntime` (OK), `cryptography` (OK), `numpy` (OK), `PIL` (OK).
  - *Wichtige Erkenntnis zu RL-Training (`microduck_rl`):* `mjlab==1.3.0` + `warp-lang==1.12.0` erfordert Python 3.12 + Linux/WSL2-CUDA-Stack (`win_arm64` hat keine CUDA-Wheels für `warp-lang`). **ONNX-Validierung, Modell-Import, Skill-Verwaltung und Remote-Training-Vorbereitung laufen nativ unter Windows!**

## 2. Verifizierte offizielle Schnittstellen- & Kompatibilitätsmatrix (Phase 2)

| Funktion | Echter Mechanismus / RPC (verifiziert in `duck-ipc-proto`) | SSH nötig? | Offline-Fallback / App-Modul |
|---|---|---|---|
| **Dynamische Skill-Liste** | `robot.skills` (`skills[]` + `built_in[]`) | Nein (Port 9444) | Sim-Adapter + lokaler Cache |
| **Skill ausführen (+ Parameter)** | `robot.do` (`{skill, command?: [x,y,z]}`) | Nein (Port 9444) | Zustands- & Range-Prüfung vor Versand |
| **Skill registrieren / entfernen** | `robot.setSkill` / `robot.removeSkill` | Nein (Port 9444) | Validierung + Rücklese-Prüfung |
| **Hub-Suche & Download** | `policy.search`, `policy.fetch`, `policy.check`, `policy.install` + direkte HF Hub API (`huggingface.co/api/models`) | Nein (Port 9444 / HTTPS) | Lokaler Katalog-Cache |
| **Modell-API-Version** | `robot.modelApi` (`1` / `2` / `3` für 65→15 Mund-Familie) | Nein (Port 9444) | Kompatibilitäts-Gate |
| **Controller-Tastenbelegung** | `pad.bindings`, `pad.bind` (`a,b,x,y,lb,rb`), `pad.status`, `pad.pair`, `pad.forget` | Nein (Port 9444) | Lokale Profile + Backup/Rollback |
| **Detektoren (Ente/Person)** | `detector.check`, `detector.install` | Nein (Port 9444) | Anzeige fehlender Detektoren |
| **Modus, Lautstärke, Spielmodi** | `robot.mode/setMode`, `robot.volume/setVolume`, `robot.flashlight`, `robot.theremin`, `robot.laserTrack`, `robot.soccer`, `robot.autonomous`, `robot.rest`, `robot.stop` | Nein (Port 9444) | Direkt live |
| **Follow-Telemetrie** | `robot.subscribe` → `robot.state.follow` (`camera`, `target`, `target_m`, `stop_m`, `clipped`, `age_ms`, `seen`) | Nein (Port 9443/9444) | Live-Overlay auf Kamerabild |
| **Präzise Gesichts-Kopfverfolgung** | Lokales ML-Kit / OpenCV Face-Tracking → `robot.head` (glatt, Totzone, Blickpausen, `walk=false`, ohne Biometrie!) | Nein (100 % lokal!) | Sofort nutzbar auf Android & Windows |
| **Firmware-Config (`robotd.toml`)** (`[follow]`, `policy.allow_community`, `[pad_imu_head_control]`, `[pad_drive]`, `[idle]`, `[media]`) | Atomare Validierung via `robotctl configure --list --json` / SSH-Config-Kanal (nur bei explizitem SSH-Handgriff) | Ja (temporär, 5 s RESET) | Zeigt ehrlichen Status + kopierbares `sudo robotctl`-Kommando |

### Controller-Zuordnung (verifiziert in `padd/src/main.rs`)
- **Nintendo Pro Controller (mitgeliefert)** vs. **Xbox / `padd`-Logik**:
  - Unten (`South`) = **`a`** (`sit_toggle`) → Nintendo-Aufdruck **`B`** / Xbox **`A`**
  - Rechts (`East`) = **`b`** (`ground_pick`) → Nintendo-Aufdruck **`A`** / Xbox **`B`**
  - Links (`West`) = **`x`** (frei) → Nintendo-Aufdruck **`Y`** / Xbox **`X`**
  - Oben (`North`) = **`y`** (`excited`) → Nintendo-Aufdruck **`X`** / Xbox **`Y`**
  - Schulter: **`lb`/`rb`** = Nintendo **`L`/`R`** (`yes`/`no`, im Fußballmodus `kick_left`/`kick_right`); Trigger **`lt`/`rt`** = **`ZL`/`ZR`** (Schnabel + Wheee / Quak, nicht umbelegbar).
  - **`+` (Start):** kurz = Aufwecken/Policy, 1,5 s = Home-Pose. **`−` (Select):** 2 s = Ruhe + Servo-Reboot (`robot.rest`), 4 s = Ausschalten (`robot.shutdown`).

## 3. Team-Aufgaben & Modul-Schnittstellen (Phasen 3–6)

1. **Shared Contracts (`shared/contract/`):** `controller_spec.json`, `robot_settings_schema.json`, `policy_contract.json` (Single Source of Truth).
2. **Android Core (`RobotCapabilitiesAndSettings.kt`, `AttentionTrackingEngine.kt`, `SkillHubAndController.kt`):**
   - Multi-Duck-Registry (T02/T41), Capability Discovery, 7-stufiger `ControlPriorityArbiter`, `SmoothFaceGazeController` (ohne Biometrie, T45), HF-Hub-Katalog + ONNX-Runtime-Validator + Smoke-Test, `SkillManager`, `ControllerConfigManager` + Profile mit Backup/Rollback, visueller Ablaufeditor.
3. **Android UI (`ControllerHelpAndConfigScreen.kt`, `AttentionAndSettingsPanels.kt`, `SkillsHubAndBuilderScreen.kt` + Integration in `MainScreen.kt` & `MicroduckViewModel.kt`):**
   - Interaktive Vektor-Controllerillustration (Vorder-/Ober-/Detailansicht, Nintendo/Xbox-Umschaltung, 4 Modi live animiert, 14 Kurzanleitungen offline), Bereich **Aufmerksamkeit** mit Live-Overlay, 12-Bereiche-Robotereinstellungen mit Info-Bottom-Sheets, Skill-App-Store + Detailseite + dynamische Steuerung + ONNX-Import + visueller Ablaufeditor.
4. **Windows Full-Stack (`robot_capabilities.py`, `attention_tracker.py`, `skill_hub.py`, `app.py`, `ui.html`):**
   - Volle Funktionsparität mit Desktop-Mehrspalten-UI, interaktiver SVG-Controller-Illustration, Mouseover- & Tastaturfokus-Tooltips, echtem `onnxruntime` Validator, Multi-Duck-Verwaltung, Profilen, HF-Hub-Store & Ablaufeditor.
5. **QA, Dokumentation & Abnahme (Phasen 5 & 6):**
   - Vollständige Dokumentation (`docs/ARCHITECTURE.md`, `DEVICE_CAPABILITIES.md`, `CONTROLLER_MAPPING.md`, `SKILL_MANAGEMENT.md`, `CUSTOM_SKILLS.md`, `TRAINING.md`, `TEST_REPORT.md`, `BUILD_AND_INSTALL.md`, `CHANGELOG.md`).
   - Automatisierte Tests für Android (JVM + isolierte `uitest` Click-Path-Tests) und Windows (`unittest` inkl. realem ONNX-Smoke-Test) entlang aller 45 Abnahmekriterien (`T01`–`T45`).
   - Datenerhaltendes `adb install -r` auf dem Pixel + Windows-Paket + OSS-Leak-Check.
