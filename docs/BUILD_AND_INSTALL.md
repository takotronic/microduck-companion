# Build-, Test- und Installationsanleitung – Microduck v3.0.0

Diese Anleitung beschreibt reproduzierbar, wie du alle drei Bestandteile der **Microduck Companion Suite** (**Android**, **Windows** und die optionale **Rust-Audio-Brücke**) baust, testest und sicher – **ohne Verlust bestehender App-Daten** – installierst.

Alle Befehle gehen davon aus, dass du dich im Stammverzeichnis des geklonten Repositories (`<repo-root>`) befindest.

---

## 1. Android-App (`org.microduck.companion`)

### Voraussetzungen
- **JDK 21** (`jvmToolchain(21)` in `android/app/build.gradle.kts`)
- **Android SDK** (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 29`)
- **ADB** (Android Platform Tools) für Geräteinstallation und Instrumentierungstests
- Android-Gerät (`arm64-v8a`) mit aktiviertem USB-Debugging

### Product Flavors & Datensicherheit
Das Android-Projekt trennt Produktiv-App und UI-Tests strikt über zwei Gradle-Flavors:

| Flavor | Paket-ID (`applicationId`) | Zweck | Schützt Live-Daten? |
|---|---|---|---|
| **`prod`** | `org.microduck.companion` | Reguläre Alltags-App mit deinen gespeicherten Enten, Profilen, Skills und SQLite-Gedächtnis | Ja – Updates immer über `adb install -r` |
| **`uitest`** | `org.microduck.companion.uitest` | Isolierte App für automatisierte Click-Path-UI-Tests | **Ja** – eigene Sandbox; Live-Daten von `org.microduck.companion` bleiben unangetastet! |

### A. JVM-Unit-Tests ausführen (ohne Gerät)
```bash
cd android
./gradlew testProdDebugUnitTest
```
*(Unter Windows PowerShell / CMD: `.\gradlew.bat testProdDebugUnitTest`)*

### B. Produktiv-APK (`prodDebug`) bauen
```bash
cd android
./gradlew assembleProdDebug
```
Ausgabepfad der APK:
```text
android/app/build/outputs/apk/prod/debug/app-prod-debug.apk
```
*(Hinweis: Der Gradle-Task `copyAudioBridgeAsset` bindet automatisch eine lokal gebaute `duck-audio-bridge`-ARM64-Binary inkl. SHA-256-Prüfsumme ein, sofern sie unter `duck-audio-bridge-rs/target/aarch64-unknown-linux-musl/release/duck-audio-bridge` vorhanden ist; fehlt sie, wird der Schritt fehlerfrei übersprungen.)*

### C. Datenerhaltend installieren (`adb install -r`)
```bash
adb install -r android/app/build/outputs/apk/prod/debug/app-prod-debug.apk
```
> **Wichtig:** Verwende für Updates auf einem bestehenden Gerät **immer** das Flag **`-r`** (*reinstall, keep application data*) und niemals `adb uninstall org.microduck.companion`, damit lokale SQLite-Daten, gespeicherte Enten-Profile und Keystore-Einträge erhalten bleiben.

### D. Isolierte UI-Click-Path-Tests (`uitest`-Flavor) ausführen
```bash
cd android
./gradlew connectedUitestDebugAndroidTest
```
Diese Tests installieren und nutzen ausschließlich `org.microduck.companion.uitest`. Deine produktive App `org.microduck.companion` und deren Daten werden dabei nicht berührt.

### E. Optionale lokale ML-Modelle (nicht in Git enthalten)
Große Modellgewichte sind bewusst aus dem Git-Repository ausgeschlossen:
- **Gemma 4 LiteRT-LM (`.litertlm`):** Herunterladbar über `python tools/download_gemma4_pixel.py` (unterliegt den Google-Gemma-Nutzungsbedingungen) und in der App importierbar unter **Einstellungen → KI-Modell & Cloud**.
- **SFace-128D Gesichtserkennung (`face_recognition_sface_2021dec.onnx`):** Optional aus OpenCV Zoo (`opencv_zoo/models/face_recognition_sface`) unter `android/app/src/main/assets/` ablegen. Fehlt die Datei, schaltet die App sauber auf den Modus ohne biometrische Personen-Erkennung zurück (die biometriefreie Gesichts-Kopfverfolgung via ML Kit funktioniert unabhängig davon immer).

---

## 2. Windows Companion (`windows/microduck/`)

### Voraussetzungen
- **Python 3.11+** (getestet unter Windows ARM64 und Windows x64)
- Kernmodule und Unit-Tests arbeiten mit Python-Standardbibliothek und degradieren fehlende optionale Pakete sauber.

### A. Virtuelle Umgebung einrichten & Abhängigkeiten installieren
```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r windows\requirements.txt
```

Inhalte von `windows/requirements.txt` (optionale Laufzeitpakete):
- `zeroconf>=0.136.0` (automatische mDNS-Entensuche im WLAN)
- `opencv-python-headless>=4.10.0` (lokaler Webcam-QR-Scanner & biometriefreies Gesichtstracking)
- `paramiko>=3.5.0` (optionaler 1-Klick-SSH-Assistent mit TOFU-Fingerabdruckprüfung)
- `cryptography>=43.0.0` (Noise `NNpsk0` & verschlüsselter `.mduck`-Abgleich)

Für lokale ONNX-Policy-Validierung und Smoke-Tests unter Windows wird zusätzlich `onnxruntime` genutzt (falls noch nicht in der Umgebung vorhanden):
```powershell
pip install onnxruntime numpy
```

### B. Windows-Unit-Tests ausführen
```powershell
cd windows
python -m unittest discover -s tests -p "test_*.py" -v
```

### C. Windows Companion starten (`Start-Microduck.cmd`)
Im Repository-Wurzelverzeichnis genügt ein Doppelklick oder Aufruf über die Konsole:
```cmd
Start-Microduck.cmd
```
`Start-Microduck.cmd` sucht die Python-Laufzeit automatisch in folgender Reihenfolge:
1. Umgebungsvariable `MICRODUCK_PYTHON` (falls gesetzt und gültig)
2. `<repo-root>\.venv\Scripts\python.exe`
3. `<repo-root>\windows\.venv\Scripts\python.exe`
4. Windows Python Launcher (`py -3`)
5. System-`python` im `PATH`

Danach startet die lokale Web-UI automatisch und steht im Browser bereit.

---

## 3. Optionale Rust-Audio-Brücke (`duck-audio-bridge-rs`)

Die optionale Audio-Brücke ermöglicht bidirektionales Audio über Mikrofon und Lautsprecher der Microduck auf Port `9446` (Noise `NNpsk0`). Sie hat **null externe Crates** (`[dependencies]` ist leer) und wird als statische ARM64-Binary ausschließlich im flüchtigen RAM (`/run`) der Ente gestartet.

### Voraussetzungen
- **Rust-Toolchain** (`rustup`, `cargo`, Edition 2021)
- Für Cross-Compilation auf die Microduck: Target `aarch64-unknown-linux-musl` sowie ein passender `aarch64-linux-musl`-Linker (bzw. `zigbuild` / Linux-Cross-Toolchain)

### A. Lokaler Krypto- & Noise-`NNpsk0`-Selbsttest
```bash
cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test
```
Prüft deterministisch alle Krypto-Primitive und den Noise-`NNpsk0`-Handshake ohne Roboter-Hardware.

### B. Statische ARM64-Release-Binary für die Microduck bauen
```bash
rustup target add aarch64-unknown-linux-musl
cargo build --manifest-path duck-audio-bridge-rs/Cargo.toml --release --target aarch64-unknown-linux-musl
```
Das kompilierte Artefakt liegt unter:
```text
duck-audio-bridge-rs/target/aarch64-unknown-linux-musl/release/duck-audio-bridge
```
Beim nächsten `./gradlew assembleProdDebug` bettet der Android-Build diese Binary automatisch in `android/app/src/main/assets/duck-audio-bridge-aarch64` ein und hinterlegt ihren SHA-256-Hash in `BuildConfig.AUDIO_BRIDGE_SHA256`, sodass der 1-Klick-SSH-Assistent die Integrität vor dem Start auf `<robot-ip>` verifizieren kann.

---

## 4. Schnelle Checkliste vor jedem Release-Build

1. **Android JVM-Tests grün:** `cd android && ./gradlew testProdDebugUnitTest`
2. **Windows Unit-Tests grün:** `cd windows && python -m unittest discover -s tests -p "test_*.py" -v`
3. **Rust-Selbsttest grün:** `cargo run --manifest-path duck-audio-bridge-rs/Cargo.toml -- --self-test`
4. **Isolierte Android UI-Tests grün:** `cd android && ./gradlew connectedUitestDebugAndroidTest`
5. **Datenerhaltendes Update auf Testgerät:** `adb install -r android/app/build/outputs/apk/prod/debug/app-prod-debug.apk`
6. **Datenschutz- & Leak-Prüfung:** Keine privaten IP-Adressen, keine lokalen Nutzerpfade, keine API-Keys und keine großen ML-Binaries im Git-Commit.
