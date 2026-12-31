# Microduck AI Companion — Developer Guide

This guide covers architecture conventions, Dual-Edition builds, shared contracts, 5-language i18n maintenance, testing, and clean public open-source releases.

---

## 1. Repository Layout

| Directory | Purpose |
| --- | --- |
| `android/` | Kotlin + Jetpack Compose Android app (Noise `NNpsk0`, WebRTC, LiteRT-LM, ML Kit, ONNX Runtime). |
| `windows/` | Python 3.11+ local companion server, SQLite memory, DPAPI secret store, and Web UI. |
| `duck-audio-bridge-rs/` | Zero-dependency static ARM64 Rust binary implementing Noise `NNpsk0` PCM audio over port `9446`. |
| `duck-audio-bridge/` | Legacy Python reference implementation and protocol tests. |
| `shared/contract/` | Single source of truth for safety test vectors, controller specs, settings schema, and policy rules. |
| `shared/i18n/` | Single source of truth for all 5 UI languages (`de`, `en`, `fr`, `es`, `zh`) and the offline Help KB. |
| `tools/` | Automated security gate (`oss_security_audit.py`), public export builder (`export_public_oss.py`), and utilities. |

---

## 2. Dual-Edition Architecture (Public OSS vs. Local Override)
Microduck supports both public open-source contributors and developers with pre-existing local installations:
- **Public Open-Source Edition:**
  - Android `applicationId`: `org.microduck.companion`
  - Default startup safety level: `DIAGNOSTIC` (Rest — motors off)
  - Clean Git history generated via `python tools/export_public_oss.py` into `dist/microduck-public-oss/`
- **Local Developer Override (Untracked):**
  - Developers can optionally configure local signing, SDK paths, or a custom `microduck.applicationId` inside untracked `android/local.properties`.
  - Never commit `local.properties`, `.keystore`, `.dpapi`, `.sqlite*`, or private assets.

---

## 3. Shared Contracts (`shared/contract/`)
Both Android and Windows consume and validate against the same contract files:
- `test_vectors.json` — Deterministic safety-gatekeeper and parser test vectors.
- `controller_spec.json` — Switch Pro & Xbox layouts, 4 D-pad modes, protected safety buttons, and offline controller guides.
- `robot_settings_schema.json` — Typed robot settings with transport annotations (`rpc`, `app_local`, `robotd_toml_ssh`), bounds, and safety confirmations.
- `policy_contract.json` — Model API families (`61→14` vs. `65→15 mouth-v1`), extension allow/block lists, size limits, and ONNX smoke-test rules.

---

## 4. Working with 5-Language i18n (`shared/i18n/`)
All UI strings live in flat dotted JSON dictionaries:
- `shared/i18n/de.json` (Deutsch)
- `shared/i18n/en.json` (English)
- `shared/i18n/fr.json` (Français)
- `shared/i18n/es.json` (Español)
- `shared/i18n/zh.json` (简体中文)
- `shared/i18n/help_and_troubleshooting.json` (8 offline chapters + 7 troubleshooting cards in all 5 languages)

### Rules for Adding or Updating Keys
1. Use flat dotted keys (`<section>.<name>`) — avoid deep nesting so Kotlin and Python loaders stay fast and simple.
2. Add every new key to **all 5 JSON files** in the same commit.
3. Keep `{placeholder}` tokens identical across every language (e.g. `{name}`, `{count}`, `{host}`).
4. Validate parity before committing:
   ```bash
   python tools/oss_security_audit.py --target .
   ```

---

## 5. Build & Test Commands

### Android (JDK 21, Android SDK 35/36)
```bash
cd android
./gradlew testProdDebugUnitTest
./gradlew assembleProdDebug
./gradlew assembleUitestDebug assembleUitestDebugAndroidTest
```
> Always run instrumented Compose UI tests against the **`uitest`** flavor (`connectedUitestDebugAndroidTest`) so production Keystore and SQLite user data remain untouched.

### Windows Companion (Python 3.11+)
```bash
cd windows
python -m unittest discover -s tests -p "test_*.py" -v
```

### Rust Audio Bridge (`duck-audio-bridge-rs`)
```bash
cargo check --manifest-path duck-audio-bridge-rs/Cargo.toml
cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test
```
Cross-compile static ARM64 binary:
```bash
rustup target add aarch64-unknown-linux-musl
cargo build --manifest-path duck-audio-bridge-rs/Cargo.toml --release --target aarch64-unknown-linux-musl
```

### Public OSS Export & Security Audit
```bash
python tools/export_public_oss.py
python tools/oss_security_audit.py --target dist/microduck-public-oss
```

---

## 6. Security & Safety Coding Rules
- Never bypass `SafetyGatekeeper` or `ControlPriorityArbiter`.
- Never execute shell strings interpolated from untrusted RPC/UI input; use fixed allowlisted argument lists.
- Never silently fall back to cloud AI endpoints when offline.
- Never add hardcoded personal LAN IPs, local filesystem paths, real API keys, or real `md1:` setup codes (use clearly synthetic test fixtures like `sk-test-...` or `192.168.1.42` in unit tests only).
