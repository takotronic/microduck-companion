# Changelog – Microduck Companion Suite

All notable changes to the **Microduck Companion Suite** (Android Companion, Windows Companion, and `duck-audio-bridge-rs`) are documented in this file. The format follows *Keep a Changelog*.

---

## [4.2.0] – 2026-12-31

### Added & Improved
- **Full ARM64 + x86_64 Multi-Architecture Release Support:**
  - **Android ABI Splits (`-Pmicroduck.abiSplits=true`):** Builds dedicated compact **`arm64-v8a`**, **`x86_64`** (full LiteRT-LM, ONNX Runtime & ML Kit support for x86_64 Chromebooks, tablets & emulators), and **`universal`** APKs automatically on every release.
  - **Windows x64 (`x86_64`) & ARM64 Verification:** Added native `windows-latest` (`x64`) test jobs in `.github/workflows/ci.yml` and `.github/workflows/release.yml`; `Start-Microduck.cmd` reports host architecture (`x64` / `ARM64`) and includes graceful core dependency fallback.
  - **Rust Audio Bridge (`aarch64` + `x86_64` musl):** Release & CI workflows compile both `aarch64-unknown-linux-musl` (Microduck robot) and `x86_64-unknown-linux-musl` (Linux x86_64 hosts/simulators).
- **5-Language Top-of-README Overview (`DE / EN / FR / ES / ZH`)** and direct APK sideloading guide.

## [4.1.0] – 2026-12-31

### Added & Improved
- **Zero-Leak Public Open-Source Export & Strict PII Security Gate:**
  - Added `--strict-pii` mode to `tools/oss_security_audit.py` scanning all text files and file/directory paths for personal names, private Android namespaces, personal duck IDs/serials, LAN subnets, and local workstation paths (without false-positiving on Spanish `feliz`/`felicidad`), and verified `.github/workflows/release.yml` in `REQUIRED_OSS_FILES`.
  - Upgraded `tools/export_public_oss.py` with automatic public Android namespace sanitization (`sanitize_public_android_namespace`) relocating `main`/`test`/`androidTest` Kotlin trees and rewriting package/path references to `org.microduck.companion` strictly inside `dist/microduck-public-oss/`, excluding internal roadmaps (`docs/V4_0_ROADMAP_AND_ARCHITECTURE.md`, `STATUS.md`), creating a clean single-commit `v4.1.0` Git history, and enforcing `--strict-pii` audit verification before succeeding.
- **Ready-to-Install Automated GitHub Releases (`.github/workflows/release.yml` & `.github/workflows/ci.yml`):**
  - Release workflow now cross-compiles `duck-audio-bridge-rs` for `aarch64-unknown-linux-musl` (`rust-lld`) and bundles `duck-audio-bridge-aarch64` directly into both the Android APK assets and the Windows Portable ZIP.
  - Produces an immediately installable **`Microduck-Android-v*.apk`** (`org.microduck.companion`, `defaultWalkMode=false` — signed with `ANDROID_KEYSTORE_B64` when configured, or signed debug APK for instant community installation otherwise) and a complete **`Microduck-Windows-v*.zip`** (with `Start-Microduck.cmd`, offline user/troubleshooting/3D-print guides, OpenSCAD toy generator, and `duck-audio-bridge-aarch64`) plus `SHA256SUMS.txt`.
  - Enabled `--strict-pii` and Python crypto/SSH test dependencies (`windows/requirements.txt` with `cryptography paramiko` fallback) across both CI and Release pipelines.
- **Out-of-the-Box Onboarding & `README.md` (`v4.1.0`):**
  - Rewrote the top of `README.md` with a 3-Minute Quickstart linking directly to the Latest GitHub Release (`Microduck-Android-v4.1.0.apk` & `Microduck-Windows-v4.1.0.zip`) and a 5-Step Out-of-the-Box Setup table covering any Microduck on any home Wi-Fi, 1-click Auto-SSH duck audio, and consent-gated in-app local AI model downloads.

## [4.0.1] – 2026-12-31

### Fixed & Improved
- **Zero-Typing 1-Click Auto-SSH Audio Setup (Android & Windows):**
  - Fixed default Microduck SSH username (`pollen` → `microduck`) and added automatic authentication cascade (auto-generated Ed25519 client keypair → optional custom password → official factory default `microduck`/`microduck` → fallback `pollen`/`pollen`).
  - Automatic SSH host-key discovery & per-duck TOFU pinning inside Android Keystore / Windows DPAPI — users no longer need to type or paste SSH fingerprints, keys, usernames, passwords, or binary paths after holding `RESET` (5 s). Only unexpected host-key changes or custom-changed Linux passwords prompt for confirmation.
  - Automatically enrolls the app's Ed25519 public key into `~/.ssh/authorized_keys` (idempotent, non-fatal on read-only homes) for passwordless recovery.
- **Persistent-First Audio Bridge & Fixed Windows Systemd Unit:**
  - Fixed `windows/microduck/ssh_bridge_wizard.py` systemd unit to include `User=microduck`, `Group=audio`, `ImportCredential=ble-psk`, `Environment=DUCK_AUDIO_BIND=0.0.0.0:9446` (removed invalid `--port` flag), `sudo -n` / `sudo -S`, and Port `9446` verification + `journalctl` diagnostics.
  - Both Android (`SshAudioBridgeInstaller.kt`) and Windows (`ssh_bridge_wizard.py`) install **persistently first** (`/var/lib/microduck-audio-bridge` + `/etc/systemd/system/microduck-audio-bridge.service` with `systemctl enable --now`) when the robot's filesystem is writable, and fall back cleanly to `/run/` on read-only shipping Yocto images with honest status reporting and 1-click recovery.
  - Fixed Gradle `merge*Assets` to depend on `copyAudioBridgeAsset` so bundled Android audio-bridge SHA-256 can never drift.
- **Real Duck Speaker Playback & ALSA Contention Fix (Rust, Android & Windows):**
  - Added ALSA `aplay` `EBUSY` retry + fallback device in `duck-audio-bridge-rs/src/main.rs` and 320 ms post-quack settle + reconnect-retry on Android so `robotd` quacks never silence spoken replies.
  - Added pure-Python `DuckNoiseAudioClient` (Noise `NNpsk0` Port `9446`) in `windows/microduck/pollen_noise.py` with automatic post-install confirmation chime, 1-click **Test-Ton auf Ente abspielen**, and live duck-speaker TTS playback (`POST /api/v4/audio/test-duck-speaker`).
  - Added `DuckNoiseAudioClient.makeTestChimeWav48k()` + 1-tap `🔊 Ton testen` on Android and automatic chime verification right after setup.
- **Updated 5-Language Offline Help & Troubleshooting (`DE / EN / FR / ES / ZH`):** Updated Chapter 3 and `no_duck_audio` guidance for zero-typing 1-click setup and persistent/1-click recovery.

## [4.0.0] – 2026-12-31

### Added
- **Pocket Mode & Multilingual Wake-Word (Android):**
  - `PocketModeController` + 5-language `WakeWordMatcher` (`"Hey Ente"`, `"Hey Duck"`, `"Salut Canard"`, `"Hola Pato"`, `"你好小鸭"`, `"Microduck"`) with trailing-command extraction, battery guard (`< 15 %` auto-pause), and persistent `MicroduckForegroundService` notification with 1-tap `STOPP` & Pocket toggle.
- **Resilient Auto-Reconnect (`ConnectionSupervisor` / `ReconnectSupervisor`):**
  - Exponential backoff (`1 s → 2 s → 4 s → 8 s → 16 s → max 30 s`) on both Android and Windows with explicit status indicator, manual cancel, and guaranteed zero motion replay on reconnect.
- **Living Companion (`ProactivePetEngine`), Grounded Episodic Memory & Offline Visual Object Recognition:**
  - Restrained background DuFlex heartbeat (preferring quiet body language, never walking, yielding immediately to STOPP/manual/skills/attention/conversation, respecting quiet hours).
  - Idempotent SQLite migration (`episodes` + `object_visual_profiles`) preserving 100 % of existing user data; real dated episodic timeline with explicit anti-hallucination prompt guard (*never invent shared experiences*).
  - 100 % offline **96-D spatial HSV + edge-orientation Visual Object Recognizer** (`< 15 ms` in RAM) + deterministic detector for 4 Bambu Lab A1 + AMS 3D-printed play tokens (`red_cube`, `blue_cup`, `yellow_star`, `green_ring`).
- **Unified Trick & Sequence Editor:**
  - Visual sequences can now bind an optional voice trigger phrase and controller button in one place across Android and Windows.
- **Bambu Lab A1 + AMS 3D-Print & Modular Speech-Play Pack:**
  - `shared/contract/speech_play_pack.json`, parametric OpenSCAD generator `tools/generate_3d_toys_scad.py`, slicing guide `docs/3D_PRINT_TOYS_AND_SPEECH_PLAY.md`, and 4 playful 5-language communication activities with clear non-therapeutic disclaimer.
- **Extended 5-Language i18n (`de/en/fr/es/zh`):** Expanded to **293 keys** per language with 100 % key & placeholder parity (including all 14 offline controller guide titles and v4.0 modules).
- **Automated GitHub Release CI (`.github/workflows/release.yml`):** Automatically audits, tests, and publishes clean public `org.microduck.companion` APK + Windows `.zip` + `SHA256SUMS.txt` on `v*` tags.

### Changed & Hardened
- **Windows Strict CSP & Unified Settings:** Extracted 100 % of JavaScript into `windows/microduck/static/app.js` with `Content-Security-Policy: script-src 'self'` (zero `'unsafe-inline'` in `script-src`, zero inline `<script>` or `on*=` attributes); merged `⚙ Werkstatt` cleanly inline into Tab `5 · Einstellungen`.
- **Android Modular Coordinator:** Extracted `V4LivingCompanionCoordinator` under `ui/main/coordinators/`.
- **Verification:** Android JVM **55/55 PASS**, Windows **58/58 PASS**, Live Windows Strict-CSP Browser Check **0 console errors / 0 CSP violations**, Public OSS Export **0 issues / 58/58 standalone Windows tests PASS**.

---

## [3.1.0] – 2026-12-30

### Added
- **Full 5-Language Internationalization (`de`, `en`, `fr`, `es`, `zh`):**
  - Shared single-source-of-truth translation bundles (`shared/i18n/{de,en,fr,es,zh}.json`, 216 keys each with 100% key & placeholder parity) and offline help knowledge base (`shared/i18n/help_and_troubleshooting.json`).
  - Step 0 Language Picker right at the start of First-Run Onboarding on both Android and Windows, plus live language switcher in Settings (no restart required) and dynamic 5-language TTS/STT locale switching on Android.
- **Unified Offline Help & Troubleshooting Center (Android & Windows):**
  - 8 beginner-friendly offline handbook chapters and 7 interactive symptom-to-fix troubleshooting cards with direct 1-tap recovery actions (`HelpCenterOverlay.kt` & `#helpCenterDialog`).
  - Direct **Pollen Browser Simulator** link (`https://huggingface.co/spaces/pollen-robotics/microduck-simulator?policy=<org/repo>`) inside Skill Detail for safe browser simulation before hardware installation.
- **Dual-Edition Open-Source Release Architecture:**
  - Public OSS defaults (`org.microduck.companion` + safe Level 1 `DIAGNOSTIC` mode) configurable locally via untracked `android/local.properties`.
  - Automated security/hygiene gate (`tools/oss_security_audit.py`) and clean fresh-history public repository exporter (`tools/export_public_oss.py`).
  - Complete GitHub open-source community kit: `CODE_OF_CONDUCT.md`, `NOTICE`, `.github/ISSUE_TEMPLATE/*`, `.github/PULL_REQUEST_TEMPLATE.md`, hardened `.github/workflows/ci.yml`, `docs/USER_GUIDE.md`, `docs/TROUBLESHOOTING.md`, `docs/DEVELOPER_GUIDE.md`, and `docs/OPEN_SOURCE_RELEASE_CHECKLIST.md`.

### Security & Stability Hardening
- **Windows:** Eliminated 100% of dynamic inline `onclick` XSS vectors in `ui.html`; added strict `Host`/`Origin` DNS-rebinding guard and constant-time CSRF comparison; enforced server-authoritative safety level & explicit `POST /api/v3/priority/clear-emergency`; allowlisted SSH bridge binary paths; added SQLite `RLock` + `PRAGMA quick_check` + corrupt-DB quarantine; atomic `.tmp` + `os.replace` DPAPI vault with corrupt-file quarantine; blocked `169.254.x.x` SSRF & CRLF WebSocket smuggling; added global toast bar & server-offline reconnect banner.
- **Android:** Fixed `ControlPriorityArbiter` permanent `MANUAL_USER` lockout; added centralized motion safety gate & `cancelAllActiveMotionJobs()` across stop/disconnect/connect/duck-switch; added prioritized `BackHandler` and hoisted root modal overlays (fixing off-screen scrolled dialogs); per-tab scroll reset; fixed WebRTC double-reload race & `WebView.destroy()`; bounded ONNX & metadata reads (preventing OOM); added `accepted: false` RPC refusal checks, skill install rollback, `ConnectionBackoff` (1–30 s), `SafetyParser.isNegatedOrQuestion()`, SSRF blocking, transactional SQLite & Keystore recovery.
- **Verification:** Android JVM **48/48 PASS**, Windows **49/49 PASS**, Live Windows Browser UI **0 console errors**, Public OSS Security Audit **0 issues**.

---

## [3.0.0] – 2026-12-30

### Hinzugefügt
- **Shared Contracts als Single Source of Truth (`shared/contract/`):**
  - `controller_spec.json` (Switch-Pro- & Xbox-Layout, 4 Steuerkreuz-Modi, 18 Bedienelemente, 14 Offline-Kurzanleitungen)
  - `robot_settings_schema.json` (strukturierte Robotereinstellungen mit Transportweg-Kennzeichnung `rpc`, `app_local`, `robotd_toml_ssh`, Min/Max-Grenzen und Sicherheitsbestätigungen)
  - `policy_contract.json` (Policy-Familien `61→14` vs. `65→15` `mouth-v1`, Whitelist/Blacklist, Größenlimits, Smoke-Test-Regeln, Range-Ablehnung ohne Clamping, 4 Referenz-Testkandidaten)
- **Vollständige Skill- & Policy-Verwaltung (Android & Windows):**
  - Dynamische Skill-Registry (`robot.skills`, `robot.do`, `robot.setSkill`, `robot.removeSkill`, `robot.modelApi`), Hugging-Face-Hub-Katalog (`policy.search`, `policy.fetch`, `policy.check`, `policy.install` + direkte Hub-API) und lokaler Offline-Katalog-Cache.
  - 12-Schritte-Installationsablauf mit Dateiendungs-Whitelist/Blacklist (blockiert u. a. `.pt`, `.py`, `.sh`, `.so`), SHA-256-Pinning, lokalem ONNX-Runtime-Smoke-Test (`float32`, NaN/Inf-Check, Differenz `> 1e-9`), Community-Opt-In (`policy.allow_community`) und strikter Range-Prüfung ohne Clamping sowie Verbot von Auto-Start nach Installation.
  - Geführter lokaler Import eigener `.onnx`-Modelle & Manifest-Pakete (Windows-Dateidialog & Android Storage Access Framework / SAF).
  - **Visueller Ablaufeditor** zum Zusammenstellen eigener Tricks ohne RL-Training (lokal orchestrierte Routinen wie z. B. „Professor“).
- **Interaktiver Controller-Konfigurator & Offline-Hilfe (Android & Windows):**
  - Vektor-Controllerillustration (Vorder-/Ober-/Detailansicht, Umschaltung Nintendo-Aufdruck vs. Xbox-Layout, Live-Animation der 4 Steuerkreuz-Modi, Mouseover-/Fokus-Tooltips unter Windows) plus 14 Offline-Kurzanleitungen.
  - Verwaltung der 6 freien Aktionstasten (`a, b, x, y, lb, rb`) via `pad.bindings`/`pad.bind`, geschützte Sicherheitstasten (`start`, `select`, `home`, `sync`, `lt`, `rt`) und lokale Controller-Profile mit Backup & Rollback.
- **Multi-Duck-Registry & Capability Discovery:**
  - Verwaltung mehrerer Microduck-Roboter mit getrennten Verbindungsprofilen sowie automatischer Abfrage von `robot.modelApi`, Detektoren (`detector.check`/`detector.install`), Skills und Kanalstatus.
- **Aufmerksamkeit & biometriefreie Gesichts-Kopfverfolgung:**
  - `SmoothFaceGazeController` auf Android (ML Kit) und Windows (OpenCV) mit Glättung, Totzone, Geschwindigkeitsbegrenzung, natürlichen Blickpausen und strikt `walk = false` – vollständig ohne Biometrie oder Fotospeicherung.
  - Live-Overlay für native Follow-Telemetrie (`robot.state.follow`) sowie 7-stufiger `ControlPriorityArbiter`.
- **Umfassende technische Dokumentation (`docs/`):**
  - `ARCHITECTURE.md`, `DEVICE_CAPABILITIES.md`, `CONTROLLER_MAPPING.md`, `SKILL_MANAGEMENT.md`, `CUSTOM_SKILLS.md`, `TRAINING.md`, `BUILD_AND_INSTALL.md`.

### Geändert
- Einheitliche, transparente Trennung in allen Einstellungsbereichen zwischen direkten Port-`9444`-RPCs, rein app-lokalen Optionen und temporären `robotd.toml`/SSH-Parametern (`robotctl configure --list --json` inkl. kopierbarer `sudo robotctl`-Befehle ohne SSH-Zwang).
- Stärkere Abgrenzung der optionalen KI-Schicht über eine strikte Tool-Grenze ohne direkten Motor- oder Shell-Zugriff.

---

## [2.1.0] – 2026-12-30

### Hinzugefügt
- **Natives Live-Tool-Calling für echte Roboterbewegung:** 8 typisierte Roboter-Werkzeuge (`duck_move`, `duck_posture`, `duck_head`, `duck_sound`, `duck_flashlight`, `duck_search_and_go`, `duck_recognize_person`, `duck_stop`) direkt in Gemini Live 1 (`BidiGenerateContent`) und OpenAI Realtime (GA + Beta) mit Rückmeldung über `toolResponse`.
- **Enten-Audio-Keepalive (`9446`):** 15-Sekunden-Keepalive (`MSG_PING`) gegen Leerlauf-Abrisse sowie Live-Banner mit 1-Tap-Buttons zum Prüfen und Neustarten der flüchtigen `/run`-Audio-Brücke.

### Geändert
- **Stabile Live-Sprachverbindung & aktuelle Modell-Defaults:** `contextWindowCompression` (`slidingWindow`) in `BidiGenerateContent` aktiviert (verhindert Abbrüche nach 2 Minuten bei laufender Live-Kamera); `gemini-live-1` und `gemini-helium` als robuste Standard-Defaults; OpenAI-Modellliste auf real verfügbare IDs bereinigt (`gpt-realtime-2.1-mini`, `gpt-realtime-2.1`, `gpt-4o`, `gpt-4o-mini`, `o4-mini`).
- **Alltags-Defaults & Gesichtserkennung:** Persistente Speicherung der Nutzer-Defaults; Hintergrund-Vorwärmung von `face_recognition_sface_2021dec.onnx` beim App-Start und automatische Personen-Erkennung im Live-Gespräch (`duck_recognize_person`).

---

## [2.0.0] – 2026-12-30

### Hinzugefügt
- **8-Anbieter-KI-Hub mit Live-Verbindungstest & dynamischem Modell-Abruf (Android & Windows):**
  - Lokal: On-Device (`LiteRT-LM` / Gemma 4) & lokaler LAN-Server (Ollama, LM Studio, llama.cpp, vLLM mit RFC-1918/Loopback/`.local`-Schutz).
  - Cloud (Opt-In): Google Gemini, OpenAI, Anthropic Claude, OpenRouter, Groq und Mistral AI (EU) – API-Keys ausschließlich verschlüsselt im Android Keystore bzw. Windows DPAPI.
- **Split-Audio/Vision-Routing:** Unabhängige Modell-Slots für Sprache/Gespräch vs. Kamera/Bilderkennung sowie konfigurierbare Live-Kamera-Brücke (`AUTO`, `NATIVE_LIVE_VIDEO`, `EXTERNAL_VISION_SLOT`, `DISABLED`).
- **Geführtes 5-Schritte-Onboarding & Verbindungszentrale:**
  - Automatische WLAN-Suche (mDNS + begrenzter `/24`-Scan ohne Android-Standortberechtigung).
  - 100 % Offline-QR-Setup-Code-Scanner (CameraX + ML Kit unter Android, OpenCV-Webcam unter Windows).
  - Live-3-Port-Diagnose-Dashboard (`9444`/`9443`/`9446`) mit Klartext-Hinweisen auf Deutsch.
- **Geführter, reversibler 1-Klick-SSH-Audio-Assistent:** Live-Port-22-Erkennung, explizite TOFU-SHA-256-Fingerabdruckbestätigung, Upload der Zero-Dependency-ARM64-`duck-audio-bridge-rs`, verpflichtender `--self-test`, Start ausschließlich im flüchtigen `/run` (null Rootfs-Änderungen) und 1-Klick-Deinstallation.

---

## [1.0.0] – 2026-12-30

### Hinzugefügt
- **Erstes sauberes Apache-2.0-Open-Source-Release** der Android- (`org.microduck.companion`) und Windows-Companion-Apps inklusive `duck-audio-bridge-rs` und `shared/contract/test_vectors.json`.
- **Deterministische Sicherheitsschicht (`SafetyGatekeeper`):** Betriebsstufenmodell, geschützte Stopp-Wörter ohne LLM-Umweg, Negations-/Zitat-/Echo-/OCR-Schutz und 1-Tap-**STOPP**-Button auf jedem Bildschirm.
- **Native Pollen-Robotics-Protokollunterstützung:** Reines Kotlin-/Python-Noise-`NNpsk0` auf Port `9444`, WebRTC-H.264-Live-Kamera + `control`-DataChannel auf Port `9443`, korrigierte `robot.enable`- und Gait-Start-Kick-Ansteuerung (`0,28 m/s` für `0,6 s`), korrigiertes Kopf-Vorzeichen (`head_pitch < 0` = Schnabel hoch) und synchrone Schnabelbewegung (`robot.mouth`).
- **Aufgeräumte UI & Dual-Themes:** Zwei 80er-inspirierte Themen, Atari-Joystick mit Deadman-Stopp, 7 Akkordeon-Einstellungsgruppen, verschlüsselter `.mduck`-Sync (AES-256-GCM + Tombstones) und isolierter Android-Test-Flavor (`org.microduck.companion.uitest`) mit automatisierten Click-Path-Tests.
