# Microduck AI Companion — Troubleshooting Guide

Every fix in this guide is also embedded **100% offline** inside the Android and Windows apps under **Help & Troubleshooting** (`shared/i18n/help_and_troubleshooting.json`) in all 5 languages (`DE / EN / FR / ES / ZH`).

---

## 1. Duck Is Not Found on Wi-Fi
**Likely causes:** Different Wi-Fi/guest network, router client isolation, active VPN, or the robot is still booting.

**Steps to fix:**
1. Confirm your phone/PC and Microduck are connected to the exact same home Wi-Fi SSID (disable VPNs and avoid guest VLANs).
2. Wait 30–45 seconds after turning on Microduck, then open **Settings → Connection & Pairing** and run **Scan LAN** again.
3. If your router blocks mDNS broadcasts, enter Microduck's local IP address directly in the connection fields and check the 3-port dashboard.

---

## 2. QR Setup Code Fails to Scan or Noise Handshake Fails
**Likely causes:** Low lighting, manual typing error, or pairing code belongs to a different Microduck.

**Steps to fix:**
1. Light the physical QR label evenly and hold your camera 15–25 cm away without glare.
2. Verify the setup code starts with `md1:` followed by the complete 64-character hexadecimal pre-shared key.
3. If you manage multiple ducks, verify the selected robot's IP address matches the `md1:` key stored for that profile.

---

## 3. No Sound from the Duck or Duck Microphone Is Silent
**Likely causes:** Audio bridge (`9446`) is not running yet (or cleared on a read-only firmware reboot), speaker is muted, or port `9446` disconnected.

**Steps to fix:**
1. Check the speaker volume slider on the **Duck** home screen and tap **Play Test Chime on Duck** (`Test-Ton auf Ente abspielen`).
2. If port `9446` is closed: hold the robot's **RESET pinhole for 5 seconds** (until it honks and blinks blue), open **Settings → Audio & Duck Bridge**, and click **Auto Setup (1-Click)** — the app automatically detects port `22`, pins the SSH host key, enrolls a local Ed25519 key, installs persistent-first (falling back cleanly to `/run/` on read-only shipping firmware), and plays a confirmation chime through the duck's speaker. No manual SSH key or password entry is required unless you changed the factory password.
3. As an instant fallback, switch audio routing to your phone or PC speaker and microphone.

---

## 4. Duck Does Not Move with Joystick or Walk Commands
**Likely causes:** Safety level is still in **Rest (`DIAGNOSTIC`)** or **Head Only**, emergency **STOP** is latched, or servos are asleep.

**Steps to fix:**
1. Check the safety mode indicator: leg locomotion requires explicitly confirming **Supervised Walk**.
2. Tap **Wake Motors** in the **Control → Joystick** panel if the robot is resting after an emergency **STOP**.
3. Check Microduck's battery level and make sure it stands cleanly on a flat, obstacle-free surface.

---

## 5. AI Does Not Reply or Times Out
**Likely causes:** No local model loaded, LAN server stopped, invalid API key, or Cloud Opt-In is disabled.

**Steps to fix:**
1. Open **Settings → AI Models & Cloud** and tap **Test Connection** to inspect the exact status.
2. **On-Device AI:** Verify a `.litertlm` model file has been imported. **LAN AI:** Verify Ollama, LM Studio, llama.cpp, or vLLM is running and listening on the configured LAN host/port.
3. **Cloud AI:** Confirm **Allow Cloud** is explicitly enabled, check your API key, and verify internet connectivity. Microduck will never silently fall back to cloud APIs when offline.

---

## 6. Camera Feed Stays Black or Freezes
**Likely causes:** WebRTC port `9443` interrupted, weak Wi-Fi signal, or another companion client already holds the video stream.

**Steps to fix:**
1. Close any other open browser tabs or apps connected to the same Microduck.
2. Tap **Refresh / Reconnect** in the camera panel to cleanly recreate the WebRTC session.
3. Verify port `9443` is green in the 3-port diagnostics dashboard and move closer to your Wi-Fi access point.

---

## 7. Gamepad Does Not Respond or Servo Overload Is Reported
**Likely causes:** Bluetooth controller asleep, wrong D-pad mode selected, or mechanical obstruction / servo overheat.

**Steps to fix:**
1. On servo overload, press **STOP** immediately, remove any obstruction, and let the joints cool for 2–3 minutes.
2. Open the **Controller** tab to verify Bluetooth pairing and confirm the expected D-pad mode is selected.
3. If buttons trigger unexpected skills, click **Reset All Bindings** or apply a known-good controller profile.

---

## Still Stuck?
Run **Live Diagnostics** under **Settings → Diagnostics & Help** to inspect ports `9444`, `9443`, `9446`, safety mode, and AI connectivity. If you open a GitHub bug report, please sanitize all logs and **never** paste API keys or `md1:` setup codes.
