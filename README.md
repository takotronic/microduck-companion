# Microduck AI Companion (`v4.2.0`)

**Open-source, local-first Android (`arm64-v8a` & `x86_64`) & Windows (`x64 / x86_64` & `ARM64`) AI Companion for the Pollen Robotics × Hugging Face Microduck robot — in 5 languages (`🇩🇪 DE` · `🇬🇧 EN` · `🇫🇷 FR` · `🇪🇸 ES` · `🇨🇳 ZH`).**

### 🌍 Multilingual Overview / Mehrsprachiger Kurzüberblick

- **🇬🇧 English:** Local-first Android (`arm64-v8a`, `x86_64`, `universal`) & Windows (`x64` Intel/AMD & `ARM64`) companion for any Pollen Robotics Microduck on any home Wi-Fi. Features deterministic hardware safety (`STOP` + `DIAGNOSTIC` boot), encrypted Noise `NNpsk0` control, live WebRTC camera, 1-click Auto-SSH duck audio, in-app local AI downloads (**Gemma 4** + **SFace** after consent), Pocket Mode, Living DuFlex Pet, Episodic Memory, and 3D-print Speech-Play.
- **🇩🇪 Deutsch:** Offene Local-First-App für **Android (`arm64-v8a`, `x86_64`, `universal`)** und **Windows (`x64` Intel/AMD & `ARM64`)** für jede Pollen Robotics Microduck in jedem Heim-WLAN — mit deterministischer Sicherheit (`STOPP` & Ruhe-Start), verschlüsselter Steuerung (`Noise NNpsk0`), Live-Kamera, 1-Klick-Enten-Audio, In-App-Download lokaler KI-Modelle (**Gemma 4** & **SFace** nach Freigabe), Taschenmodus, lebendigem DuFlex-Haustier und 3D-Druck-Sprachspiel.
- **🇫🇷 Français:** Compagnon open-source et local-first pour **Android (`arm64-v8a`, `x86_64`, `universal`)** et **Windows (`x64` & `ARM64`)** dédié au robot Pollen Robotics Microduck : sécurité matérielle déterministe (`STOP`), contrôle chiffré Noise `NNpsk0`, caméra WebRTC, audio 1 clic, téléchargement intégré de modèles locaux (**Gemma 4** + **SFace**) et interface complète en 5 langues.
- **🇪🇸 Español:** Aplicación open-source local-first para **Android (`arm64-v8a`, `x86_64`, `universal`)** y **Windows (`x64` y `ARM64`)** para cualquier robot Pollen Robotics Microduck en cualquier Wi-Fi doméstico: seguridad determinista (`PARAR`), control cifrado Noise `NNpsk0`, cámara WebRTC, audio en 1 clic, descarga integrada de modelos locales (**Gemma 4** + **SFace**) y 5 idiomas.
- **🇨🇳 简体中文：** 面向 Pollen Robotics Microduck 机器人的开源本地优先伴侣应用，全面支持 **Android（`arm64-v8a` / `x86_64` / 通用版）** 与 **Windows（`x64` Intel/AMD 与 `ARM64`）**：确定性硬件安全急停、Noise `NNpsk0` 加密控制、WebRTC 实时画面、一键小鸭音频桥接、授权后应用内下载本地模型（**Gemma 4** + **SFace**）及完整 5 国语言界面。

> **Safety First:** Every motion command passes through a deterministic, LLM-independent `SafetyGatekeeper`. Both Android and Windows companions always boot in **Mode 1 (`DIAGNOSTIC` / Rest — motors off)**, require explicit human confirmation before enabling **Supervised Walk**, never replay queued motion commands after an auto-reconnect, and keep a red **STOP** emergency button one tap away on every screen.

---

## Download & 3-Minute Quickstart (ARM64 & x86_64)

Get the ready-to-run downloads from **[Latest GitHub Release (`v4.2.0`)](https://github.com/takotronic/microduck-companion/releases/latest)** — no compiler, SDK, or manual Rust build required:

| Platform & CPU Architecture | Download File | Best For |
| :--- | :--- | :--- |
| **Android ARM64 (`arm64-v8a`)** | [`Microduck-Android-v4.2.0-arm64-v8a.apk`](https://github.com/takotronic/microduck-companion/releases/latest) | **Recommended for 99% of Android phones** (Pixel, Samsung, Xiaomi, OnePlus, etc.) — compact & fast |
| **Android x86_64 (`x86_64`)** | [`Microduck-Android-v4.2.0-x86_64.apk`](https://github.com/takotronic/microduck-companion/releases/latest) | **x86_64 Chromebooks, Intel/AMD Android tablets & Android Studio x86_64 emulators** (full LiteRT-LM + ONNX + ML Kit!) |
| **Android Universal** | [`Microduck-Android-v4.2.0-universal.apk`](https://github.com/takotronic/microduck-companion/releases/latest) | Contains ARM64 + x86_64 — choose this if you are unsure of your device's CPU |
| **Windows x64 (`x86_64`) & ARM64** | [`Microduck-Windows-x64-ARM64-v4.2.0.zip`](https://github.com/takotronic/microduck-companion/releases/latest) | **All Windows 10/11 PCs (Intel/AMD x64 & Snapdragon/ARM64)** — unzip & double-click `Start-Microduck.cmd` |
| **Linux Audio Bridge (Standalone)** | [`duck-audio-bridge-linux-aarch64` / `x86_64`](https://github.com/takotronic/microduck-companion/releases/latest) | Optional standalone static musl binaries (already bundled inside all Android APKs & the Windows ZIP!) |
| **Checksums** | [`SHA256SUMS.txt`](https://github.com/takotronic/microduck-companion/releases/latest) | SHA-256 verification hashes for every release artifact |

> **How to install the Android APK (Direct Sideload):** Tap the `.apk` file right on your Android device → allow *"Install unknown apps"* once for your browser/file manager → tap **Install**. The APK is signed and ready to run immediately without Google Play or a PC!

### 5-Step Out-of-the-Box Setup *(Works with ANY Microduck on ANY Home Wi-Fi)*

| Step | Action | What Happens Automatically |
| :--- | :--- | :--- |
| **1. Install & Launch** | Install `Microduck-Android-v4.2.0-arm64-v8a.apk` (or `-x86_64.apk`) on Android, or unzip `Microduck-Windows-x64-ARM64-v4.2.0.zip` and double-click `Start-Microduck.cmd`. | App opens the **Step 0 Language Picker** (`DE / EN / FR / ES / ZH`) and creates a clean local profile. |
| **2. Connect Your Duck** | Tap **Scan Wi-Fi** (mDNS + local subnet discovery) and scan your duck's **Setup QR Code** offline. | Pairs securely via encrypted **Noise `NNpsk0`** (`9444`) and live **WebRTC H.264 camera** (`9443`) — works on any home router with zero hardcoded IPs or serials. |
| **3. 1-Click Duck Audio** *(optional)* | Hold the duck's **`RESET`** button for 5 seconds, then click **Auto-SSH Duck Audio**. | Automatically pins the per-duck SSH host key (TOFU), enrolls an Ed25519 key, uploads the bundled ARM64 `duck-audio-bridge-aarch64`, installs persistently (or cleanly in `/run/` on read-only images), and plays a confirmation chime through the duck's speaker. |
| **4. Enable Local AI** *(optional)* | Open **Settings → AI Models** to download **Gemma 4 E2B / E4B** + **SFace** in-app (after consent) on Android, or point Windows to local **Ollama / LM Studio** (or opt into Cloud). | 100% local-first by default with zero silent cloud fallback; API keys stay encrypted in Android Keystore / Windows DPAPI. |
| **5. Start Safely** | Begins in **Mode 1 (`DIAGNOSTIC` / Rest — motors off)**. Switch to **Head Tracking** or confirm **Supervised Walk** whenever ready. | Every motion command passes `SafetyGatekeeper`, with a red **STOP** button one tap away on every screen. |

---

## What's New in `v4.2.0`

- **Full Multi-Architecture Support (`ARM64` + `x86_64`):**
  - **Android ABI Splits:** Releases now ship compact, dedicated **`arm64-v8a`** (~130 MB, ~2.5× smaller for smartphones!), **`x86_64`** (full LiteRT-LM, ONNX Runtime & ML Kit support for x86_64 Chromebooks, Intel/AMD tablets & emulators), and **`universal`** APKs.
  - **Windows x64 (`x86_64`) & ARM64:** Actively tested on native GitHub **`windows-latest` (`x64`)** runners in CI and Release workflows alongside ARM64; `Start-Microduck.cmd` detects & displays host architecture and bootstraps `.venv` automatically.
  - **Rust Audio Bridge (`aarch64` + `x86_64`):** Releases compile both `aarch64-unknown-linux-musl` (for the real Microduck robot) and `x86_64-unknown-linux-musl` (for x86_64 Linux hosts/simulators).
- **5-Language Top-of-README Overview (`DE · EN · FR · ES · ZH`)** and clear APK sideloading guide.

## Previous Highlights (`v4.1.0` & `v4.0`)

- **Ready-to-Install GitHub Releases with Bundled Rust Audio Bridge:** Every `v*` tag automatically cross-compiles `duck-audio-bridge-rs` (`aarch64-unknown-linux-musl`) and bundles it directly inside both **`Microduck-Android-v*.apk`** (immediately installable) and **`Microduck-Windows-v*.zip`** (portable with `.venv` auto-bootstrap in `Start-Microduck.cmd`).
- **Zero-Leak Public Open-Source Architecture & Strict PII Audit:** Automated `--strict-pii` security gate in `tools/oss_security_audit.py` and clean public Android namespace sanitization (`org.microduck.companion`) in `tools/export_public_oss.py`, enforced automatically on every CI run and release build.
- **Zero-Typing 1-Click Auto-SSH Duck Audio (`v4.0.1` + `v4.1.0`):** Automatic `microduck` SSH auth cascade + Ed25519 key enrollment + per-duck Keystore/DPAPI TOFU host-key pinning, persistent-first systemd install with clean `/run/` fallback, ALSA `EBUSY` retry, and built-in confirmation chime on both Android and Windows.
- **In-App Local AI Model Manager (Consent-Gated):** Download and verify optional **Gemma 4 E2B / E4B** and **SFace** weights directly from within the app after explicit consent, keeping Git and release artifacts lightweight and license-compliant.
- **Full `v4.0` Living Companion Suite Included:**
  - **Pocket Mode & Resilient Auto-Reconnect:** Hands-free multilingual wake-word service (`"Hey Ente"`, `"Hey Duck"`, `"Salut Canard"`, `"Hola Pato"`, `"你好小鸭"`, `"Microduck"`) with exponential-backoff reconnection and zero motion replay.
  - **Living DuFlex Pet, Grounded Episodic Memory & Offline Visual Object Recognition:** Restrained proactive moods respecting quiet hours, verified anti-hallucination local memory timeline, and `< 15 ms` on-device visual object/token recognition.
  - **Unified Tricks & Bambu Lab A1 + AMS 3D-Print Speech-Play Pack:** Pair visual action sequences with voice triggers and gamepad buttons, plus parametric OpenSCAD toys ([`tools/generate_3d_toys_scad.py`](tools/generate_3d_toys_scad.py)) and 5-language playful activities ([`shared/contract/speech_play_pack.json`](shared/contract/speech_play_pack.json)) *(experimental playful communication module, not a medical/therapeutic device)*.

---

## Key Highlights

- **5-Language Internationalization (`DE / EN / FR / ES / ZH`):**
  - Single-source-of-truth translation bundles in [`shared/i18n/`](shared/i18n/) (`de.json`, `en.json`, `fr.json`, `es.json`, `zh.json`) with automated 100% key and `{placeholder}` parity verification in CI.
  - First-run **Step 0 Language Picker** and instant live switching across UI, STT/TTS locales, and offline documentation.
- **100% Local-First & Privacy-Preserving by Default:**
  - **Android:** On-device multimodal **Gemma 4** via Google LiteRT-LM, local speech recognition & offline TTS, privacy-first `SmoothFaceGaze` head tracking (no photos or biometrics), and optional consent-gated local SFace-128D recognition (raw frames discarded immediately in RAM).
  - **Windows:** Strict-CSP (`script-src 'self'`) desktop web cockpit, local LAN AI server support (Ollama, LM Studio, llama.cpp, vLLM), Windows DPAPI secret vault, and encrypted `.mduck` device sync.
  - **Zero Silent Cloud Fallback:** All 6 cloud providers (Google Gemini, OpenAI, Anthropic Claude, OpenRouter, Groq, Mistral AI) require explicit opt-in (`allowCloud == true`).
- **Native Pollen Robotics Microduck Transport & Bundled Rust Audio Bridge:**
  - Encrypted **Noise `NNpsk0`** (X25519 + ChaCha20-Poly1305) over Wi-Fi RPC (`9444`) and live WebRTC H.264 camera + `control` DataChannel (`9443`).
  - **Zero-Dependency Static ARM64 Rust Audio Bridge (`duck-audio-bridge-rs`, Port `9446`):** Streams Microduck's built-in PDM microphone and RK809 speaker with TOFU SHA-256 SSH host-key pinning, mandatory `--self-test`, ALSA contention retry, and zero shell RPCs.
- **Verified ONNX Skills, Visual Sequence Editor & Gamepad Configurator:**
  - 12-step policy safety gate (strict file whitelist blocking `.py`/`.sh`/`.pt`/`.so`, SHA-256 verification, ONNX Runtime smoke test, API dimension check `61→14` vs. `65→15 mouth-v1`, opt-in community catalog, and no auto-start on install).
  - Interactive Nintendo / Xbox gamepad diagram, 4 D-pad modes, protected safety buttons, local profiles, and direct launch link to the Pollen Browser Simulator.
- **Built-In Offline Help & Troubleshooting Center:**
  - 8 beginner-friendly offline chapters and 7 interactive symptom-to-fix cards in [`shared/i18n/help_and_troubleshooting.json`](shared/i18n/help_and_troubleshooting.json) accessible on both Android and Windows without internet access.

---

## Architecture Overview

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                   Microduck Companion (Android / Windows)                  │
│  ┌──────────────┐   ┌───────────────────────┐   ┌───────────────────────┐  │
│  │ 5-Lang UI &  │   │ Deterministic         │   │ Optional AI Hub       │  │
│  │ Help Center  │──▶│ SafetyGatekeeper &    │◀──│ Local LiteRT / LAN    │  │
│  │ (DE/EN/FR/   │   │ ControlPriorityArbiter│   │ or Opt-In Cloud Tools │  │
│  │  ES/ZH)      │   └───────────┬───────────┘   └───────────────────────┘  │
│  └──────────────┘               │ Typed, bounds-checked RPCs only          │
└─────────────────────────────────┼──────────────────────────────────────────┘
                                  │ Noise NNpsk0 (X25519 + ChaCha20-Poly1305)
                 ┌────────────────┼────────────────┐
                 ▼                ▼                ▼
          Port 9444 (RPC)   Port 9443 (WebRTC)  Port 9446 (Optional)
          robotd / skills   H.264 + DataChan    duck-audio-bridge-rs
                 └────────────────┼────────────────┘
                                  ▼
                 Pollen Robotics × Hugging Face Microduck
```

---

## Repository Structure

```text
Microduck/
├── android/                  # Jetpack Compose Android app (Kotlin, LiteRT-LM, Noise NNpsk0, WebRTC)
├── windows/                  # Python Windows companion server, pet/memory core & Strict-CSP Web UI
├── duck-audio-bridge-rs/     # Zero-dependency static ARM64 Rust Noise NNpsk0 audio bridge
├── duck-audio-bridge/        # Legacy Python reference audio bridge
├── shared/
│   ├── contract/             # Shared safety, controller, settings, speech-play & policy contracts
│   └── i18n/                 # 5-language UI bundles (de/en/fr/es/zh) & offline Help KB
├── tools/                    # Strict-PII security audit, public OSS export, model & 3D-toy helpers
├── docs/                     # User, Troubleshooting, 3D-Print, Developer, Safety & Architecture guides
└── Start-Microduck.cmd       # Portable Windows launcher (auto-bootstraps .venv)
```

---

## Building from Source (Developers)

### 1. Android Companion
- **Requirements:** JDK 21, Android SDK (API 35/36), Android device (`arm64-v8a`).
- Run JVM unit tests:
  ```bash
  cd android
  ./gradlew testProdDebugUnitTest
  ```
- Build & install:
  ```bash
  ./gradlew assembleProdDebug
  adb install -r app/build/outputs/apk/prod/debug/app-prod-debug.apk
  ```
- Run isolated UI Click-Path tests (separate `*.uitest` package ID so user Keystore data is never touched):
  ```bash
  ./gradlew connectedUitestDebugAndroidTest
  ```

### 2. Windows Companion
- **Requirements:** Python 3.11+
- Run unit tests:
  ```bash
  cd windows
  python -m unittest discover -s tests -p "test_*.py" -v
  ```
- Start the companion server & UI:
  ```cmd
  Start-Microduck.cmd
  ```

### 3. Static ARM64 Rust Audio Bridge (`duck-audio-bridge-rs`)
- Verify build and run Noise `NNpsk0` crypto self-test:
  ```bash
  cargo check --manifest-path duck-audio-bridge-rs/Cargo.toml
  cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test
  ```
- Cross-compile static ARM64 binary for Microduck:
  ```bash
  rustup target add aarch64-unknown-linux-musl
  rustup component add llvm-tools-preview
  RUSTFLAGS="-C linker=rust-lld" cargo build --manifest-path duck-audio-bridge-rs/Cargo.toml --release --target aarch64-unknown-linux-musl
  ```

### 4. Dual-Edition Workflow & Zero-Leak Public Export
- **Public Open-Source Edition (default):** Uses package ID & namespace `org.microduck.companion` and boots in `DIAGNOSTIC` (Rest) mode.
- **Local Maintainer Override (untracked):** Developers keeping an existing private Android installation can set `microduck.applicationId` inside untracked `android/local.properties` without affecting the repository.
- **Generate a Clean Public Export & Run Strict PII Security Gate:**
  ```bash
  python tools/export_public_oss.py
  python tools/oss_security_audit.py --target dist/microduck-public-oss --strict-pii
  ```

---

## Documentation
- **[User Guide](docs/USER_GUIDE.md)** — First-run setup, QR pairing, safety modes, 1-click audio bridge, skills & backups
- **[3D-Print Toys & Speech-Play Guide](docs/3D_PRINT_TOYS_AND_SPEECH_PLAY.md)** — Bambu Lab A1 + AMS slicing settings, parametric OpenSCAD generator & extensible 5-language Speech-Play pack
- **[Troubleshooting Guide](docs/TROUBLESHOOTING.md)** — Step-by-step fixes for Wi-Fi, QR, audio, motion, AI, camera & gamepads
- **[Developer Guide](docs/DEVELOPER_GUIDE.md)** — Dual-edition builds, shared contracts, adding languages, and testing
- **[Architecture](docs/ARCHITECTURE.md)** · **[Skill Management](docs/SKILL_MANAGEMENT.md)** · **[Controller Mapping](docs/CONTROLLER_MAPPING.md)** · **[Open-Source Release Checklist](docs/OPEN_SOURCE_RELEASE_CHECKLIST.md)**

---

## Optional Local Models (Downloaded Separately After Consent)
Large ML weights are never stored in Git:
- **Gemma 4 LiteRT-LM (`.litertlm`):** Download in-app from **Settings → AI Models & Cloud** after explicit consent (subject to Google's Gemma Terms of Use), or manually via `python tools/download_gemma4_pixel.py`.
- **SFace Face Recognition (`face_recognition_sface_2021dec.onnx`):** Optional model from OpenCV Zoo downloadable in-app after consent (or placed in `android/app/src/main/assets/`; both apps gracefully degrade when omitted).

---

## Attribution & License
- Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
- Built for the **Pollen Robotics × Hugging Face Microduck** ecosystem ([pollen-robotics/microduck](https://github.com/pollen-robotics/microduck) · [Hugging Face Pollen Robotics](https://huggingface.co/pollen-robotics)). This is an independent community open-source project and is not officially affiliated with or endorsed by Pollen Robotics or Hugging Face.
