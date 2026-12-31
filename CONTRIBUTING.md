# Contributing to Microduck AI Companion

Thank you for helping improve Microduck! Because this project controls real physical robotics hardware and handles local camera and audio streams, every contribution must uphold our hardware safety, privacy, and localization invariants.

Please read and follow our [Code of Conduct](CODE_OF_CONDUCT.md).

---

## Non-Negotiable Safety & Privacy Invariants
1. **Deterministic Safety Gatekeeper:** LLMs (local or cloud) must **never** emit direct motor, servo, or shell commands. All physical actions must pass through `SafetyGatekeeper` (`android/.../SafetyGatekeeper.kt` and `windows/microduck/safety.py`) and match `shared/contract/test_vectors.json`.
2. **Safe Public Startup Default (`DIAGNOSTIC`):** Both Android and Windows companions must always start in **Operating Level 1 (`DIAGNOSTIC` / Rest)** with locomotion locked. Walking (`SUPERVISED_PLAY`) requires explicit user confirmation.
3. **Offline-First & No Silent Cloud Fallback:** Cloud APIs are strictly opt-in (`allowCloud == true`). Never fall back silently to a cloud provider when offline or when a local model fails.
4. **No Secrets, PII, or Model Weights in Git:** Never commit API keys (`sk-`, `AIza`, `ghp_`, `hf_`), real QR pairing codes (`md1:...`), `.sqlite*`, `.db`, `.dpapi`, `.mduck`, `local.properties`, personal paths, personal LAN IPs, private photos, or `.litertlm` / `.onnx` weights.
5. **Reversible Robot Add-ons Only:** Any optional robot-side helper (such as `duck-audio-bridge-rs`) must stay in volatile `/run/` or `/var/lib/robot/`, never modify Pollen's read-only rootfs or existing services (`robotd`, `mediad`, `btd`, `duck-gateway`), and never expose a shell/command-execution endpoint.

---

## 5-Language Internationalization (`shared/i18n/`) Guidelines
Microduck ships with 5 first-class languages: **German (`de`), English (`en`), French (`fr`), Spanish (`es`), and Simplified Chinese (`zh`)**.

When adding or editing user-facing strings:
- Add the key to **all 5 files** (`shared/i18n/{de,en,fr,es,zh}.json`) using flat dotted keys (e.g. `section.key_name`).
- Preserve **100% identical `{placeholder}` variable names** across every language (e.g. `{name}`, `{count}`, `{host}`).
- If updating offline help chapters or troubleshooting cards, update all 5 language entries in `shared/i18n/help_and_troubleshooting.json`.
- Run `python tools/oss_security_audit.py --target .` to verify JSON syntax, key parity, and placeholder parity before opening a PR.

---

## Pull Request Workflow & Verification
1. Fork the repository and create a focused feature or bugfix branch.
2. Keep changes scoped and include unit tests for any safety, protocol, parser, or i18n change.
3. Run the full local verification suite before opening a PR:

```bash
# 1. Android JVM unit tests
cd android && ./gradlew testProdDebugUnitTest

# 2. Windows Python core tests
cd ../windows && python -m unittest discover -s tests -p "test_*.py" -v

# 3. Rust Noise NNpsk0 check & self-test
cd .. && cargo check --manifest-path duck-audio-bridge-rs/Cargo.toml
cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test

# 4. OSS security, hygiene & 5-language i18n parity audit
python tools/oss_security_audit.py --target .
```

## Isolated UI Tests on Android
Always run Compose instrumented UI tests against the **`uitest`** flavor (`./gradlew connectedUitestDebugAndroidTest`), never against the `prod` flavor, to avoid clearing user Keystore credentials on development devices.
