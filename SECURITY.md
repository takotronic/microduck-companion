# Security Policy

## Security & Hardware Safety Model
Microduck AI Companion is designed around strict local-first privacy and deterministic hardware safety boundaries:

- **Safe Public Default (`DIAGNOSTIC`):** Every installation starts in **Operating Level 1 (`DIAGNOSTIC` / Rest)** with locomotion disabled. Enabling `SUPERVISED_PLAY` (walking or Follow Me) requires explicit user confirmation, and the server/gatekeeper enforces all safety limits authoritatively.
- **Secret Storage:** API keys and Pollen `md1:...` robot setup codes are stored exclusively in **Android Hardware Keystore (AES-256-GCM)** (`android:allowBackup="false"`) and **Windows DPAPI (`CryptProtectData`)**. Secrets and biometric face profiles are **never** included in `.mduck` encrypted sync bundles.
- **Authenticated Local Robot Transport:** All robot communication uses Pollen's **Noise `NNpsk0`** protocol (X25519 + ChaCha20-Poly1305) bound to the robot's physical QR pre-shared key (`9444`, `9443`, and optional audio bridge `9446`).
- **Audio-Only Bridge (`duck-audio-bridge-rs`):** Runs solely in volatile `/run/`, verifies SSH host keys via TOFU SHA-256, runs a mandatory `--self-test`, and exposes strictly binary PCM audio framing and ping/pong — **zero shell execution, zero motor RPCs, zero rootfs writes**.
- **Verified ONNX Policy Gate:** Community policies are opt-in only. Every imported or downloaded policy passes a strict file-extension whitelist (blocking `.py`, `.sh`, `.pt`, `.so`, executables), SHA-256 verification, model-API dimension validation, and an ONNX Runtime smoke test with no auto-start after installation.
- **No Unattended Movement:** Walking and teleoperation require explicit supervision confirmation and continuous deadman heartbeats; **STOP** immediately zeroes velocity, cancels all active motion jobs, and disables the walking policy (`robot.enable {"on": false, "toggle": false}`).

---

## Automated Security Auditing
This repository includes `tools/oss_security_audit.py` (enforced in CI on every push and pull request) to block accidental commits of API keys, real `md1:` setup codes, local user paths, oversized binaries, or unverified files.

---

## Reporting a Vulnerability
Please **do not** open a public GitHub issue for security vulnerabilities.

Instead, use **GitHub Private Vulnerability Reporting** in this repository (`Security → Advisories → Report a vulnerability`), including:
- Affected component (`android`, `windows`, `duck-audio-bridge-rs`, or `shared`)
- Reproduction steps and impact assessment (especially any safety-gate bypass or credential exposure)
- Suggested mitigation (if available)

We aim to acknowledge reports within 72 hours and coordinate a fix prior to public disclosure.
