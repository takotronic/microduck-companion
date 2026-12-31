# Microduck AI Companion — User Guide

Welcome to the **Microduck AI Companion** (`v3.1.0`) for **Android** and **Windows**. This guide walks you through setup, everyday operation, safety modes, audio, AI configuration, skills, controller mapping, and encrypted backups — completely beginner-friendly and privacy-first.

---

## 1. First Launch & Language Selection
On first launch, Microduck opens the **Onboarding Tutorial**:
1. **Step 0 — Choose Your Language:** Select **Deutsch (`de`)**, **English (`en`)**, **Français (`fr`)**, **Español (`es`)**, or **简体中文 (`zh`)**. Your choice updates the UI, speech recognition (STT), text-to-speech (TTS), and the built-in Offline Help Center immediately.
2. **Steps 1–5 — Guided Setup:** Reviews hardware safety, Wi-Fi/QR pairing, camera & audio, local vs. optional cloud AI, and safe first movements.
3. You can change languages or reopen the tutorial anytime under **Settings → Appearance & Language** or **Settings → Diagnostics & Help**.

---

## 2. Finding & Pairing Your Microduck
1. Power on your Microduck and wait 30–45 seconds until it joins the same home Wi-Fi network as your phone or PC (avoid guest networks and VPNs).
2. Open **Settings → Connection & Pairing** and select **Scan LAN**. Microduck searches via mDNS and local `/24` subnet discovery (no Android Location permission required).
3. Scan the physical **`md1:` QR setup code** printed on your robot using the built-in offline QR scanner (CameraX + ML Kit on Android; OpenCV webcam on Windows).
4. Confirm the **3-Port Status Dashboard**:
   - **Port `9444` (RPC Control):** Noise `NNpsk0` encrypted robot commands.
   - **Port `9443` (WebRTC Camera):** Live H.264 video stream and `control` DataChannel.
   - **Port `9446` (Optional Audio Bridge):** Microduck's built-in microphone and speaker.

---

## 3. Safety Modes & Emergency STOP
Microduck enforces a deterministic, AI-independent `SafetyGatekeeper`:

| Safety Mode | Level | What Is Allowed |
| --- | --- | --- |
| **Rest (`DIAGNOSTIC`)** | Default on every launch | Motors off. Safe for voice chat, camera inspection, diagnostics, and setup. |
| **Head Only** | Head, beak & posture | Safe expressive gaze, beak lip-sync, and head aiming; legs stay locked. |
| **Supervised Walk (`SUPERVISED_PLAY`)** | Full locomotion | Requires explicit confirmation. Use only on a flat, obstacle-free floor under direct supervision. |

- **Red STOP Button:** Visible on every screen. One tap immediately zeroes velocity, cancels all active motion jobs, and disables the walking policy (`robot.enable {"on": false, "toggle": false}`).
- **Deadman Joystick:** Releasing the manual joystick immediately stops robot movement.

---

## 4. Camera, Attention & Privacy
- **Live Camera (`Control → Joystick`):** Stream live H.264 video and ask *"What do you see?"* or *"Who is there?"*.
- **Attention & Gaze (`Control → Attention`):**
  - **Look at Me (`SmoothFaceGaze`):** Tracks face coordinates in RAM only — **zero saved photos, zero biometrics, no walking**.
  - **Watch People / Ducks / Everything:** Uses Microduck's built-in detectors safely in head-only mode.
  - **Follow Me:** Activates walking only after confirming the explicit safety checkbox.
- **Optional Local Person Memory (`Memory`):** Requires explicit consent, stores only local 128-D SFace embeddings on your device, and discards raw camera frames immediately.

---

## 5. Optional Duck Audio Bridge (Port `9446`)
By default, you can speak using your phone or PC microphone and speaker. To speak directly through Microduck's built-in PDM microphone and RK809 speaker:
1. Open **Settings → Audio & Duck Bridge** and run the guided **1-Click SSH Installer**.
2. Verify the displayed **SHA-256 SSH host fingerprint (TOFU)**.
3. The installer uploads the static ARM64 binary (`duck-audio-bridge-rs`), verifies it via `--self-test`, and launches it solely inside volatile `/run/` (zero changes to Pollen's root filesystem).
4. After rebooting the duck, `/run/` is clean again — simply relaunch the bridge whenever desired, or switch back to phone/PC audio in one tap.

---

## 6. Local-First AI & Optional Cloud Hub
Microduck works **100% locally** out of the box with zero cloud accounts:
- **On-Device AI (Android):** Import a Gemma 4 `.litertlm` model under **Settings → AI Models & Cloud**.
- **Local LAN Server (Android & Windows):** Connect to Ollama, LM Studio, llama.cpp, or vLLM on your local network.
- **Optional Cloud Providers (Opt-In Only):** Google Gemini, OpenAI, Anthropic Claude, OpenRouter, Groq, and Mistral AI. Cloud access is disabled by default (`allowCloud == false`) and never activates silently when offline.
- **Split Audio/Vision Routing:** Assign independent models for Voice/Chat vs. Camera Vision, and click **Test Connection** to verify reachability before chatting.

---

## 7. Skills, Verified ONNX Policies & Sequence Editor
Open the **Skills** tab to run tricks, browse policies, or build custom routines:
- **12-Step Policy Safety Gate:** Every imported or downloaded policy is checked against a strict file-extension whitelist (blocking `.py`, `.sh`, `.pt`, `.so`), SHA-256 digest, model API compatibility (`61→14` vs. `65→15 mouth-v1`), and an ONNX Runtime smoke test. Installed policies never auto-start.
- **Community Opt-In:** Third-party Hugging Face policies are disabled by default until you explicitly enable **Allow Community Policies**.
- **Visual Sequence Editor (`Skills → Custom`):** Build multi-step tricks (head moves, quacks, pauses, expressions) with zero RL training, or load the built-in *"Professor"* example.
- **Pollen Browser Simulator:** Use **Open Pollen Browser Simulator** to preview behaviors safely in your browser before running on hardware.

---

## 8. Gamepad Controller & Profiles
Open the **Controller** tab for interactive gamepad guidance and button customization:
- Toggle between **Nintendo** and **Xbox** labels and switch between **Front**, **Top**, and **Detail** views.
- Understand the 4 D-pad control modes: **Move Only**, **Head Only**, **Head + Move**, and **Body + Head**.
- Bind skills to the 6 action buttons (`A`, `B`, `X`, `Y`, `LB`, `RB`). Safety buttons (`Start`, `Select`, `Home`, `Sync`, `LT`, `RT`) are permanently protected.
- Save multiple layouts as local **Controller Profiles** for one-click switching.

---

## 9. Multi-Duck Registry & Encrypted Backups (`.mduck`)
- **Multiple Robots:** Register several Microducks with independent connection profiles under **Settings → Robot & Capabilities**. Switching ducks automatically stops any active motion jobs.
- **Encrypted Backup & Sync:** Under **Settings → Backup & Device Sync**, export or import an AES-256-GCM encrypted `.mduck` archive protected by your passphrase. For your security, API keys, `md1:` QR setup codes, and biometric face profiles are **never** included in `.mduck` exports.
