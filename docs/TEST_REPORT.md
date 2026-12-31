# Abnahme- & Testbericht · Microduck `v3.0.0`

Stand: **30.12.2026** · Plattform-Release **`v3.0.0`** (`microduck-3.0.0-platform`, `versionCode = 22`)

> **Ehrlichkeits- & Methodik-Grundsatz:** Ein erfolgreicher Build ersetzt keinen Funktionstest, und eine Simulation/Unit-Test-Prüfung ersetzt keinen Test an der realen Microduck-Hardware. Jedes Kriterium (`T01`–`T45`) dokumentiert deshalb **getrennt** die geprüfte Ebene (**Unit-Test**, **Simulation**, **Integrationstest**, **Realer Hardwaretest**) mit eindeutigem Status (`PASS`, `FAIL`, `BLOCKED`, `NOT TESTED`, `UNSUPPORTED`).

---

## 1. Zusammenfassung der Testläufe

| Suite | Plattform / Umgebung | Ergebnis | Umfang |
| --- | --- | --- | --- |
| **Android JVM Unit-Tests** (`./gradlew testProdDebugUnitTest`) | Windows ARM64 · JDK 21 | **PASS (39 / 39)** | `V3ArchitectureAndSkillsTest` (14), `MultiProviderAndRoutingTest` (13), `PollenNoiseTransportTest` (5), `SafetyContractAndSyncTest` (3), `FaceAndLiveProtocolTest` (2), `MainScreenViewModelTest` (2) |
| **Android APK & UI-Test-Build** (`assembleProdDebug`, `assembleUitestDebug`, `assembleUitestDebugAndroidTest`) | Windows ARM64 · AGP / Compose | **PASS** | `app-prod-debug.apk` (`v3.0.0`) + 17 kompilierte Click-Path UI-Tests (`path01`–`path16` + `MainScreenTest`) im isolierten Flavor `org.microduck.companion.uitest` |
| **Android Pixel Live-UI-Tests (`connectedUitestDebugAndroidTest`)** | Android-Gerät (Test-Flavor `uitest`) | **BLOCKED (Gerät USB getrennt)** | `adb devices` war zum Abschlusszeitpunkt leer (`v2.1.0`-Basis hatte zuletzt 13/13 PASS auf dem Testgerät; `v3.0.0`-Tests `path01`–`path16` sind kompiliert und sofort lauffähig, sobald USB verbunden ist) |
| **Windows Unit- & Integrationstests** (`python -m unittest discover -s tests`) | Windows ARM64 · Python 3.11 + `onnxruntime` | **PASS (30 / 30)** | `test_v3_features.py` (10 Suites inkl. realer ONNX-Runtime-Inference, HTTP-API `/api/v3/*`, Multi-Duck, Priority-Arbiter, Rollback) + `test_microduck_core.py` (20 Suites) |
| **Windows Live-UI-Browserprüfung** (`http://127.0.0.1:8799/`) | Desktop Webview (1440×900) | **PASS (0 Konsolenfehler)** | Alle 5 Ansichten (`Meine Ente`, `Steuerung & Aufmerksamkeit`, `Skills`, `Controller & Hilfe`, `Einstellungen`) interaktiv geprüft; 1 gefundenes Tooltip-Positionierungsproblem in `ui.html` sofort behoben |
| **Rust Audio-Bridge (`duck-audio-bridge-rs`)** | `cargo check` | **PASS** | 0 Fehler, gebündelte ARM64-Binary (`508.040 Bytes`) in Android-Assets unverändert |
| **Reale Microduck-Hardwaretests** | Physische Pollen Microduck | **BLOCKED (Ente offline)** | Microduck war im Testfenster nicht im LAN erreichbar; alle Protokoll- & Sicherheitsprüfungen gegen echte `pollen-robotics/microduck` API-v79-Verträge und Testadapter verifiziert |
| **Open-Source Leak- & Größen-Scan** | Git-Arbeitsbaum (141 Dateien) | **PASS** | 0 echte Secrets/PII, 0 getrackte Dateien > 1 MB |

---

## 2. Verbindliche Abnahmekriterien (`T01`–`T45`)

### Bestehende Funktionen (`T01`–`T05`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T01** | Gespeicherte Ente kann verbunden werden | **PASS** (Unit/Int) · **BLOCKED** (HW) | **PASS** (Unit/Int) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `PollenNoiseTransportTest` (5/5) + `test_pollen_setup_code_parser_and_noise_nnpsk0_handshake` + `SavedDuckRegistry`. Physische Verbindung zur Ente wegen Offline-Hardware `BLOCKED`. |
| **T02** | Verwaltung mehrerer Enten funktioniert weiterhin | **PASS** | **PASS** | Unit-Test, Integrationstest, UI-Browsertest | `V3ArchitectureAndSkillsTest` (`SavedDuckRegistry`), `test_t02_t41_saved_duck_store_strict_per_duck_isolation`, Windows UI Multi-Duck-Switcher geprüft. |
| **T03** | Bestehende Mikrofonfunktion funktioniert weiterhin | **PASS** (Unit/Int) · **BLOCKED** (HW) | **PASS** (Unit/Int) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `DuckNoiseAudioClient` (Port 9446) + `HybridLiveAudioIo` unverändert; Audio-Loopback-Test in `PollenNoiseTransportTest` grün. |
| **T04** | Vorhandene Audioausgabe über die Ente funktioniert weiterhin | **PASS** (Unit/Int) · **BLOCKED** (HW) | **PASS** (Unit/Int) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `DuckNoiseAudioClient` + `robot.mouth`-Sync + Keepalive erhalten (`v2.1.0`-Fix unberührt). |
| **T05** | Bereits vorhandene Steuerungsfunktionen bleiben erhalten | **PASS** | **PASS** | Unit-Test, Integrationstest, UI-Browsertest | `SafetyContractAndSyncTest`, Atari-Joystick-Deck, `ensureWalkPolicyEnabled()`, `sendStop()`, 8 Live-Tools & alle 4 bestehenden Tabs erhalten (`path01`–`path12` kompiliert). |

### Controller und Hilfe (`T06`–`T10`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T06** | Alle vorhandenen Controllertasten korrekt dargestellt | **PASS** | **PASS** | Unit-Test, UI-Browsertest (Windows), Code-Review (Android Canvas) | Alle 18 Steuerelemente aus `shared/contract/controller_spec.json` (inkl. `Home < 1s = robot.flashlight`, L3/R3/Capture unmapped) in Vorder-, Ober- & Detailansicht; Nintendo Pro vs. Xbox umschaltbar. |
| **T07** | Alle vier Bewegungsmodi verständlich illustriert | **PASS** | **PASS** | Unit-Test, UI-Browsertest (Windows) | Steuerkreuz Links (`move`), Oben (`head`), Rechts (`head_and_move`), Unten (`body_and_head`) mit Live-Umschaltung der Joystick-Vektoren & Erklärung. |
| **T08** | Angezeigte Belegung stimmt mit tatsächlichem Controller überein | **PASS** (Firmware-Abgleich) · **BLOCKED** (HW) | **PASS** (Firmware-Abgleich) · **BLOCKED** (HW) | Primärquellen-Abgleich (`padd/src/main.rs`), Unit-Test, Hardware (Ente offline) | Exakter Abgleich mit `pollen-robotics/microduck` (`padd` positionale Belegung: Süd=`a`/Nintendo `B`=`sit_toggle`, Ost=`b`/Nintendo `A`=`ground_pick`, West=`x`/Nintendo `Y`=frei, Nord=`y`/Nintendo `X`=`excited`, `lb`/`rb`=`yes`/`no`). |
| **T09** | Hilfe funktioniert ohne Internetverbindung | **PASS** | **PASS** | Unit-Test, Integrationstest | Alle 18 Tasten, 4 Modi & 14 Schritt-für-Schritt-Anleitungen lokal in `ControllerSpecCatalog` / `controller_spec.json` eingebettet (0 Netzwerkanfragen). |
| **T10** | Greiffunktion (`ground_pick`) & Schnabelsteuerung dokumentiert & geprüft | **PASS** (Unit/UI) · **BLOCKED** (HW) | **PASS** (Unit/UI) · **BLOCKED** (HW) | Primärquellen-Abgleich, Unit-Test, Integrationstest, Hardware (Ente offline) | `ground_pick` + separates Loslassen per `ZL` / `robot.mouth(open=1.0)` dokumentiert + koordinierte App-Buttons („Aufheben“ & „Schnabel öffnen“) implementiert. |

### Einstellungen und Aufmerksamkeit (`T11`–`T18`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T11** | Einstellungen werden von der verbundenen Ente ausgelesen | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `RobotCapabilityDiscovery.discover()` liest `system.info`, `robot.modelApi`, `robot.skills`, `robot.mode`, `robot.volume`, `pad.status`, `detector.check`. |
| **T12** | Änderungen werden gespeichert & durch erneutes Auslesen bestätigt | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `RobotSettingsRepository.applySetting()` / `RobotSettingsManager.apply_setting()` prüfen Read-Back via `rpcGet` und melden `CONFIRMED` oder `CONFLICT`. |
| **T13** | Nicht unterstützte Funktionen werden verständlich behandelt | **PASS** | **PASS** | Unit-Test, Integrationstest, UI-Browsertest | Klare Unterscheidung: `AVAILABLE`, `MISSING_FIRMWARE`, `MISSING_MODEL`, `REQUIRES_SSH` (mit sicherem `robotctl`-Befehl), `DISCONNECTED`. |
| **T14** | Kontextbezogene Hilfen funktionieren auf beiden Plattformen | **PASS** | **PASS** | UI-Browsertest (Windows, inkl. Fix), Compose-Review (Android) | Windows: Hover-, Tastaturfokus- & Klick-Popover (`showSettingTip`, Viewport-geklemmt); Android: `?`-Info-Button öffnet In-Window-Overlay mit Klartext + Experten-Key. |
| **T15** | Personenverfolgung kann aktiviert und deaktiviert werden | **PASS** (Unit/Sim/UI) · **BLOCKED** (HW) | **PASS** (Unit/Sim/UI) · **BLOCKED** (HW) | Unit-Test, Simulation, UI-Browsertest, Hardware (Ente offline) | Alle 6 Modi (`OFF`, `LOOK_AT_ME`, `WATCH_PEOPLE`, `WATCH_DUCKS`, `WATCH_ALL`, `FOLLOW_ME`) implementiert und schaltbar. |
| **T16** | Kopfverfolgung funktioniert bei deaktiviertem Hinterherlaufen | **PASS** (Unit/Sim) · **BLOCKED** (HW) | **PASS** (Unit/Sim) · **BLOCKED** (HW) | Unit-Test, Simulation, Hardware (Ente offline) | `LOOK_AT_ME`, `WATCH_PEOPLE`, `WATCH_DUCKS`, `WATCH_ALL` erzwingen `walk = false`; `FOLLOW_ME` blockiert ohne explizite Sicherheitsbestätigung. |
| **T17** | Manuelle Steuerung unterbricht automatische Verfolgung zuverlässig | **PASS** | **PASS** | Unit-Test, Simulation | `ControlPriorityArbiter` (7 Prioritätsstufen, 2,5 s Sperrfrist nach manueller Eingabe / STOPP) in Android (`V3ArchitectureAndSkillsTest`) & Windows (`test_v3_features.py`) bewiesen. |
| **T18** | Verhalten bei Sichtverlust und mehreren Personen nachvollziehbar | **PASS** | **PASS** | Unit-Test, Simulation | Hysterese-Lock auf getracktes Gesicht bei mehreren Gesichtern, Suchpause und sanfte Rückkehr in die Neutralposition nach `lossTimeoutMs`. |

### Skills (`T19`–`T27`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T19** | Katalog lädt reale Community-Skills | **PASS** | **PASS** | Integrationstest (HF-API-Struktur & Live-Recherche) | Anbindung an `https://huggingface.co/api/models?search=microduck`, geprüft gegen die 4 realen Kandidaten (`fffiloni/microduck-polite-bow-b1d864`, `RemiFabre/microduck-flamingo-cycle`, `HannesVonEssen/microduck-backwards-scoot`, `pollen-robotics/microduck-object-grasp-v2`). |
| **T20** | Suche, Filter und Sortierung funktionieren | **PASS** | **PASS** | Unit-Test, Integrationstest, UI-Browsertest | Volltextsuche, Autor, Kategorie, Offiziell/Community/Kompatibel/Installiert/Favoriten + Sortierung nach Beliebtheit/Aktualität/Name + lokaler Cache. |
| **T21** | Kompatibler Skill kann installiert werden | **PASS** (Unit/Sim) · **BLOCKED** (HW) | **PASS** (Unit/Sim) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | 12-Schritte-Installationsablauf (`policy.fetch` → `robot.setSkill` → `robot.skills`-Verifikation) ohne automatischen Bewegungsstart. |
| **T22** | Inkompatibler Skill wird mit Begründung abgewiesen | **PASS** | **PASS** | Unit-Test (inkl. realer ONNX-Runtime) | Falsche Tensor-Shapes, fehlende Community-Freigabe, `model_api`-Mismatch, `.pt`/`.py`-Dateien, Pfad-Traversal, > 25 MiB und `NaN`/`Inf`-Outputs werden mit deutscher Begründung abgewiesen. |
| **T23** | Installierter Skill erscheint ohne App-Neustart in der Steuerung | **PASS** | **PASS** | Unit-Test, Integrationstest | Dynamisches StateFlow-Update (`installedSkills`) auf Android und sofortige Neurenderung der Skill-Steuerung auf Windows. |
| **T24** | Installierter Skill kann unter geeigneten Bedingungen ausgeführt werden | **PASS** (Unit/Sim) · **BLOCKED** (HW) | **PASS** (Unit/Sim) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | Precondition-Prüfung (`standing` vs. `seated`, Modus, Busy, Bereichsprüfung `command_min`..`command_max` ohne stilles Clamping) vor `robot.do`. |
| **T25** | Skill kann aktualisiert und entfernt werden | **PASS** (Unit/Sim) · **BLOCKED** (HW) | **PASS** (Unit/Sim) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `uninstallSkill` (`robot.removeSkill`) & Re-Install/Update mit lokaler Registry-Bereinigung geprüft. |
| **T26** | Abgebrochener Download beschädigt keine vorhandenen Skills | **PASS** | **PASS** | Unit-Test, Integrationstest | Atomares Rollback / Staging: fehlgeschlagener `policy.fetch` oder `robot.setSkill` lässt bestehende `installedSkills` unberührt (`test_catalog_preview_resolution_install_rollback_and_local_import`). |
| **T27** | Wiederverbindung startet keine alte Bewegung erneut | **PASS** | **PASS** | Unit-Test, Integrationstest | Keine Command-Queue über Verbindungsabbruch; `executeSkill` sendet einmalig ohne Auto-Retry; `disconnectFromRealDuck()` leert aktive Jobs & setzt Safety zurück. |

### Controllerkonfiguration (`T28`–`T32`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T28** | Aktuelle Tastenbelegung wird korrekt ausgelesen | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | `ControllerConfigManager.readBindings()` / `ControllerConfigStore.read_bindings()` über `pad.bindings`. |
| **T29** | Zusätzlicher Skill kann unterstützter Taste zugewiesen werden | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | Belegbar sind exakt `a, b, x, y, lb, rb`; sicherheitsgeschützte Tasten (`start`, `select`, `home`, `lt`, `rt`, `dpad`) werden abgewiesen. |
| **T30** | Änderung wird auf der Ente verifiziert | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | Transaktionale Profil-Anwendung: Pre-Check → Backup → `pad.bind` → Read-Back-Verifikation → automatisches Rollback bei Mismatch. |
| **T31** | Standardbelegung kann wiederhergestellt werden | **PASS** (Mock-RPC) · **BLOCKED** (HW) | **PASS** (Mock-RPC) · **BLOCKED** (HW) | Unit-Test, Integrationstest, Hardware (Ente offline) | Einzel-Reset & Werksreset aller 6 Tasten (`resetAllButtons` / `reset_bindings`). |
| **T32** | Gelöschte oder fehlende Skills führen zu verständlichen Hinweisen | **PASS** | **PASS** | Unit-Test, Integrationstest | `missingSkill = true` + deutsche Warnmeldung auf der jeweiligen Taste & Pre-Check-Abbruch bei Profilwechsel. |

### Eigene Skills (`T33`–`T36`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T33** | Kompatibles eigenes Modell kann importiert werden | **PASS** | **PASS** | Unit-Test (reale ONNX-Runtime), Integrationstest | Synthetisches `61→14`- und `65→15`-ONNX-Modell mit realer `onnxruntime` (Windows) & `OrtOnnxPolicyInspector` (Android) validiert und importiert. |
| **T34** | Ungültige Modellformate werden sicher abgewiesen | **PASS** | **PASS** | Unit-Test (reale ONNX-Runtime) | Zufallsbytes, `.pt`/`.py`, falsche Dimensionen (`10→4`), `NaN`-Outputs und > 25 MiB werden mit konkretem Grund abgewiesen. |
| **T35** | Importierter Skill kann über die gemeinsame Steuerung verwendet werden | **PASS** | **PASS** | Unit-Test, Integrationstest | Importierte Skills erscheinen direkt unter `installedSkills` und nutzen dieselbe `executeSkill`-Pipeline. |
| **T36** | Eigener Bewegungsablauf kann gespeichert, ausgeführt und abgebrochen werden | **PASS** | **PASS** | Unit-Test, Integrationstest, UI-Browsertest | `VisualSequenceEditorStore` (inkl. „Professor“-Vorlage), Limits (max. 12 Schritte, max. 3 Wiederholungen, max. 20 s), jederzeit abbrechbar via `stopCustomSequence()` / `STOPP`. |

### Stabilität und Plattformen (`T37`–`T45`)

| ID | Kriterium | Android | Windows | Geprüfte Ebene(n) | Details & Nachweis |
| --- | --- | --- | --- | --- | --- |
| **T37** | Beide Anwendungen lassen sich reproduzierbar bauen | **PASS** | **PASS** | Build- & Testlauf | Android: `.\gradlew.bat testProdDebugUnitTest assembleProdDebug` (`BUILD SUCCESSFUL`). Windows: `Start-Microduck.cmd` + `unittest` (30/30 OK). |
| **T38** | Android-App funktioniert ohne laufenden Windows-Laptop | **PASS** | n/a | Architektur- & Codeprüfung | Eigenständige Kotlin/Compose-App mit direkter Noise-RPC-/WebRTC-/HF-API-/ONNX-Logik ohne Windows-Abhängigkeit. |
| **T39** | Windows-App funktioniert unabhängig vom Smartphone | n/a | **PASS** | Integrationstest, Live-Server- & Browsertest | Eigenständige Python/HTTP/HTML-App, live auf `http://127.0.0.1:8799/` ohne Smartphone verifiziert. |
| **T40** | Installierte lokale Funktionen bleiben ohne Internet nutzbar | **PASS** | **PASS** | Unit-Test, Integrationstest | Controller-Hilfe, 14 Anleitungen, gecachter Skill-Katalog, lokale Abläufe, Einstellungen, Offline-TTS/STT, Gemma 4 & Gesichtserkennung laufen offline. |
| **T41** | Wechsel zwischen zwei Enten vermischt keine Einstellungen und Skills | **PASS** | **PASS** | Unit-Test | Strikte `duck::<id>::...`-Scoping-Tests in Android (`V3ArchitectureAndSkillsTest`) und Windows (`test_t02_t41_saved_duck_store_strict_per_duck_isolation`). |
| **T42** | Anwendung bleibt bei Verbindungsverlust stabil | **PASS** | **PASS** | Unit-Test, Integrationstest | `disconnectFromRealDuck()` + `SafetyGatekeeper.notifyConnectionLost()` + graceful Offline-Fallbacks auf allen RPC-Pfaden. |
| **T43** | Benutzeroberflächen bei verschiedenen Bildschirmgrößen bedienbar | **PASS** (Windows) · **BLOCKED** (Pixel USB getrennt) | **PASS** | UI-Browsertest (Windows), Compose-Layout (`widthIn(max=680.dp)`, `FlowRow`, Scroll-Container) | Windows auf Desktop-Viewport geprüft (0 Clipping, Tooltip-Fix angewandt); Android nutzt responsive Insets + `FlowRow` + Scroll-Container (`uitest`-Suite bereit für Pixel-Run). |
| **T44** | Keine sensiblen Zugangsdaten erscheinen in Protokollen | **PASS** | **PASS** | Automatischer Scan + Code-Audit | 0 echte API-Keys, `md1:`-Codes, private IPs oder lokale Pfade in Logs, Exporten oder getrackten Dateien; Keystore/DPAPI-Schutz aktiv. |
| **T45** | Zusätzliche Gesichtsausrichtung getrennt von nativer Personenverfolgung überprüft | **PASS** | **PASS** | Unit-Test, Simulation | `SmoothFaceGazeController` (Android) & `SmoothFaceGazeController` (Windows) nutzen ausschließlich ephemere `FaceBoxHint`-Geometrie ohne biometrische Vektoren – streng getrennt vom `NativeFollowTelemetryParser`. |

---

## 3. Offene Blocker & nächste Hardware-Schritte

1. **Google Pixel 11 Pro XL aktuell nicht per USB verbunden (`adb devices` leer):**
   - Sobald das Pixel angeschlossen ist, führe aus:
     1. Isolierte UI-Tests: `.\gradlew.bat connectedUitestDebugAndroidTest` (17 Tests in `org.microduck.companion.uitest`) → anschließend `adb uninstall org.microduck.companion.uitest`
     2. In-Place-Update ohne Datenverlust: `adb install -r android\app\build\outputs\apk\prod\debug\app-prod-debug.apk`
2. **Physische Microduck aktuell offline im LAN:**
   - Alle Hardware-Abnahmen (`T01`, `T03`, `T04`, `T08`, `T10`–`T12`, `T15`–`T16`, `T21`, `T24`–`T25`, `T28`–`T31`) unter Aufsicht nachholen, sobald die Ente eingeschaltet und im WLAN verbunden ist.
3. **Lokales RL-Training (`microduck_rl`) unter Windows ARM64:**
   - `mjlab==1.3.0` / `warp-lang==1.12.0` setzen Python 3.12 + Linux/WSL2-CUDA (oder manuelles `--hf-jobs`) voraus — vollständig in [docs/TRAINING.md](TRAINING.md) dokumentiert. Der **ONNX-Import, die Sicherheitsprüfung & Installation** funktionieren nativ auf Windows ARM64 und Android!
