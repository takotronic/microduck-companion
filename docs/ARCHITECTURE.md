# Systemarchitektur – Microduck Companion v3.0.0

Diese Dokumentation beschreibt die technische Gesamtarchitektur der **Microduck Companion Suite v3.0.0** für **Android** (`org.microduck.companion`, Jetpack Compose / Kotlin) und **Windows** (`windows/microduck/`, Python 3.11+ / Web-UI) im Zusammenspiel mit dem **Pollen Robotics × Hugging Face Microduck**-Roboter.

> **Grundprinzip:** Sicherheit, Nachvollziehbarkeit und lokale Funktionsfähigkeit stehen an erster Stelle. Kein KI-Modell und kein externer Skill hat jemals direkten Zugriff auf Motoren oder eine System-Shell. Jede Bewegung durchläuft deterministische Sicherheits- und Prioritätsprüfungen.

---

## 1. Gesamtbild & Kommunikationstopologie

Beide Begleit-Apps (Android und Windows) arbeiten vollständig eigenständig und teilen sich dieselben fachlichen Verträge (`shared/contract/`).

```mermaid
flowchart LR
  subgraph Duck["Microduck-Roboter (Linux ARM64)"]
    BTD["btd / RPC-Lane (TCP 9444, Noise NNpsk0)"]
    GW["duck-gateway + mediad (TCP 9443, WebRTC H.264 + control DC)"]
    BRIDGE["duck-audio-bridge-rs (optional, TCP 9446, Noise NNpsk0, /run)"]
    ROBOTD["robotd (50-Hz-Policies, Kinematik, Sicherheit)"]
    PADD["padd (Gamepad-Daemon & Tastenbelegung)"]
    UPD["updaterd / Policy-Verwaltung"]
    SSH["SSH / robotctl (temporär via 5-s-RESET)"]

    BTD --> ROBOTD
    BTD --> PADD
    BTD --> UPD
    GW --> ROBOTD
    SSH --> ROBOTD
  end

  subgraph Clients["Companion-Clients (Android & Windows)"]
    UI["Benutzeroberfläche (Compose / Desktop-Web-UI)"]
    CORE["20 Fachkomponenten + ControlPriorityArbiter"]
    SAFE["SafetyGatekeeper (deterministisch)"]
    CONTRACT["Shared Contracts (shared/contract/*.json)"]
    AI["Optionale KI-Schicht (strikt über Tool-Grenze)"]

    UI --> CORE
    AI -->|"Nur typisierte Tool-Aufrufe"| CORE
    CORE --> SAFE
    CONTRACT -.->|"Single Source of Truth"| CORE
  end

  SAFE <-->|"JSON-RPC über Noise NNpsk0 (9444)"| BTD
  CORE <-->|"WebRTC Video + control DC (9443)"| GW
  CORE <-->|"Bidirektionales PCM-Audio (9446)"| BRIDGE
  CORE -.->|"Nur bei explizitem Nutzer-Handgriff"| SSH
```

---

## 2. Die 20 fachlichen Komponenten

Die Architektur gliedert alle Aufgaben auf Android und Windows in **20 klar abgegrenzte fachliche Komponenten**. Jede Komponente besitzt eindeutige Verantwortlichkeiten und definierte Schnittstellen.

| # | Komponente | Zuständigkeit & Aufgaben |
|---|---|---|
| 1 | **Device Management** | Verwaltung mehrerer Microduck-Roboter (**Multi-Duck-Registry**): Speichern von Roboternamen, Factory-IDs (`robotId`), Adressen (`<robot-ip>`), Verbindungsprofilen und sicherem Wechsel zwischen mehreren Enten ohne Vermischung von Zuständen. |
| 2 | **Connection Management** | Aufbau, Überwachung und Wiederherstellung aller Netzwerkkanäle: automatische WLAN-Suche (mDNS + begrenzter `/24`-LAN-Scan), Offline-QR-Setup-Code-Parsing (`md1:<robot_id>:<64hex>`), Noise-`NNpsk0`-Handshake (Port `9444`), WebRTC-Signalisierung (Port `9443`) und Keepalive-Überwachung. |
| 3 | **Robot Protocol** | Typisierte Kodierung und Dekodierung aller offiziellen JSON-RPC-Methoden (`robot.*`, `pad.*`, `policy.*`, `detector.*`, `system.*`), strikte Feldprüfung (kompatibel zu `deny_unknown_fields` in `duck-ipc-proto`) sowie einheitlicher Simulationsadapter für Offline-Tests. |
| 4 | **Capability Discovery** | Dynamische Abfrage der tatsächlichen Roboterfähigkeiten nach dem Verbinden: Firmware-Version, `robot.modelApi` (`1`, `2` oder `3` für `mouth-v1`), verfügbare Detektoren (`detector.check`), geladene Skills (`robot.skills`), aktive Transportkanäle (`9444`/`9443`/`9446`) und optionaler SSH-Konfigurationsstatus. |
| 5 | **Robot State** | Zentrales, reaktives Zustandsmodell der verbundenen Ente: Haltung (`standing`, `sitting`, `fallen`, `unknown`), Motor-/Policy-Zustand, Akkustand, Motortemperatur, aktiver Spielmodus, Follow-Telemetrie (`robot.state.follow`) sowie Zeitstempel zur Erkennung veralteter Daten. |
| 6 | **Motion Control** | Sichere Ansteuerung von Gehen (`robot.move` inkl. Start-Kick ab `0,28 m/s` für `0,6 s` zur Überwindung der `0,15 m/s`-Gait-Schwelle), Kopf/Hals (`robot.head` mit korrektem Kinematik-Vorzeichen `head_pitch < 0` = Schnabel hoch), Schnabel (`robot.mouth`), Haltung (`sit_toggle`) und Deadman-Stopp beim Loslassen. |
| 7 | **Safety Control** | Deterministischer `SafetyGatekeeper` und 7-stufiger `ControlPriorityArbiter`: prüft Betriebsstufen, Haltungs-Vorbedingungen (`standing`/`seated`), geschützte Stopp-Wörter (ohne LLM-Umweg), Range-Grenzen (ohne stilles Clamping) und stellt den jederzeit erreichbaren roten **STOPP**-Auslöser bereit. |
| 8 | **Audio** | Steuerung des Roboter-Lautsprechers (`robot.volume`/`setVolume`, `robot.sound`), optionale bidirektionale Sprachbrücke über `duck-audio-bridge-rs` (Port `9446`, 120-Hz-Hochpass, Noise-Gate, hardware-synchronisiertes Echo-Blanking, 15-s-Keepalive) und synchrone Schnabelbewegung (~25 Hz). |
| 9 | **Camera** | Live-H.264-Kamerastream über WebRTC (Port `9443`), Frame-Bereitstellung für Blickverfolgung, QR-Erkennung und Vision-Analyse, Qualitätskonfiguration (`media.quality`) sowie datenschutzfreundliche Verarbeitung (Rohbilder bleiben ausschließlich im flüchtigen RAM). |
| 10 | **Tracking** | Zwei sauber getrennte Pfade: (a) **Präzise, biometriefreie Gesichts-Kopfverfolgung** (`SmoothFaceGazeController`) lokal auf Android (ML Kit) und Windows (OpenCV) mit Glättung, Totzone, Geschwindigkeitsbegrenzung und Blickpausen (`walk=false`) → `robot.head`; (b) Telemetrie- und Overlay-Anbindung für die native Roboter-Verfolgung (`[follow]`, `robot.state.follow`). |
| 11 | **Settings** | Strukturierte Verwaltung aller Robotereinstellungen auf Basis von `robot_settings_schema.json` mit klarer Kennzeichnung des Transportwegs (`rpc`, `app_local`, `robotd_toml_ssh`), verständlichen Info-Erklärungen, Sicherheitsbestätigungen (`safety_confirm`) und Live- vs. Neustart-Hinweisen. |
| 12 | **Controller Management** | Interaktive Verwaltung des mitgelieferten Switch-Pro-Controllers (und Xbox-Gamepads): Kopplung (`pad.pair`/`pad.forget`), Status (`pad.status`), Tastenbelegung der 6 freien Aktions-Tasten (`pad.bindings`/`pad.bind`), lokale Profile mit Backup/Rollback sowie Schutz aller sicherheitsrelevanten Systemtasten. |
| 13 | **Skill Registry** | Zentrales Bestandsverzeichnis aller auf der verbundenen Ente verfügbaren Skills (`robot.skills`: `built_in[]` und benutzerdefinierte `skills[]`), lokal gespeicherter Abläufe sowie verknüpfter Metadaten (`entry_pose`, `kind`, `model_api`, Parameterbereiche). |
| 14 | **Skill Repository** | Anbindung an offizielle und Community-Skill-Quellen: Suche über die Hugging-Face-Hub-API (`https://huggingface.co/api/models`) und Roboter-RPC (`policy.search`), Offline-Katalog-Cache, Vorschau-Auflösung (`preview.mp4`/GIF) sowie Kompatibilitäts- und Sicherheitskennzeichnung. |
| 15 | **Skill Installation** | Geführter 12-Schritte-Installations- und Deinstallationsablauf (`policy.fetch`, `policy.check`, `policy.install`, `robot.setSkill`, `robot.removeSkill`) mit Whitelist/Blacklist-Prüfung, SHA-256-Pinning, lokalem ONNX-Smoke-Test, Community-Opt-In und Rücklese-Prüfung (ohne Auto-Start). |
| 16 | **Skill Execution** | Zustands- und sicherheitsgeprüfte Ausführung von nativen Skills (`robot.do` inkl. optionalem `command: [x, y, z]`), lokal orchestrierten Abläufen und Emotion-Animationen – mit strikter Prüfung von `entry_pose`, `model_api`, Parameter-Ranges und sauberem Abbruch über `robot.stop`. |
| 17 | **Skill Import** | Lokaler Import eigener `.onnx`-Modelle und Manifest-Pakete (Windows-Dateiauswahl bzw. Android Storage Access Framework / SAF) sowie visueller Ablaufeditor zum Erstellen eigener Tricks ohne RL-Training. |
| 18 | **Help System** | Interaktive, vollständig offline verfügbare Hilfe: Vektor-Controllerillustration (Vorder-/Ober-/Detailansicht, Nintendo-/Xbox-Umschaltung, 4 Modi live animiert), 14 Schritt-für-Schritt-Kurzanleitungen, kontextbezogene Einstellungs-Erklärungen und erststartbares 5-Schritte-Onboarding. |
| 19 | **Diagnostics** | Live-3-Port-Dashboard (`9444`/`9443`/`9446`), Klartext-Fehlerdiagnose auf Deutsch, Anzeige der Firmware-/Modell-API-Version, Detektor-Status, SSH-Assistenten-Status (inkl. TOFU-Fingerabdruckprüfung) sowie direkter Zugriff auf `robot.rest` (Ruhe & Servo-Neustart). |
| 20 | **User Preferences** | Plattformlokale Nutzereinstellungen: Design-Thema, Controller-Layout-Ansicht (Nintendo Pro vs. Xbox), bevorzugte Audio-/Kamera-Schalter, verschlüsselte Ablage sensibler Daten (Android Keystore / Windows DPAPI) und verschlüsselter `.mduck`-Abgleich (AES-256-GCM, ohne Roboterschlüssel oder Biometrie). |

---

## 3. Shared Contracts (`shared/contract/`)

Um Funktionsparität zwischen Android (Kotlin) und Windows (Python) dauerhaft zu sichern, liegen alle verbindlichen Fachspezifikationen zentral in `shared/contract/` als **Single Source of Truth**:

| Datei | Zweck | Konsumenten |
|---|---|---|
| `shared/contract/controller_spec.json` | Verbindliche Beschreibung des Switch-Pro- und Xbox-Layouts, aller 4 Steuerkreuz-Modi, aller 18 Bedienelemente (inkl. `bindable` und `safety_protected`) sowie der 14 Offline-Kurzanleitungen. | Android Controller-UI & Konfigurator, Windows SVG-Controller & Tooltips, Unit-Tests |
| `shared/contract/robot_settings_schema.json` | Deklaratives Schema der Robotereinstellungen mit deutschen Beschreibungen, Datentypen, Min/Max/Step-Grenzen, Default-Werten, Transportweg (`rpc`, `app_local`, `robotd_toml_ssh`), `safety_confirm` und Neustart-Anforderungen. | Android Einstellungs-Panels & Info-Sheets, Windows Einstellungs-UI, Validierungstests |
| `shared/contract/policy_contract.json` | Verbindlicher Vertrag für Policy-Familien (`61→14` vs. `65→15` `mouth-v1`), Sicherheitsregeln (Dateiendungs-Whitelist/Blacklist, Größenlimits, Float32-Pflicht, Smoke-Test-Schwelle `1e-9`, Range-Ablehnung ohne Clamping) und die 4 Referenz-Testkandidaten. | Android ONNX-Validator & Skill-Hub, Windows `onnxruntime`-Validator & Skill-Hub, Paritätstests |
| `shared/contract/test_vectors.json` | Deterministische Testvektoren für den `SafetyGatekeeper`: Betriebsstufen, geschützte Stopp-Wörter, Negations-/Zitat-Filter, Echo-/OCR-/LLM-Quellenabweisung und `sit_toggle`-Zustandsmaschine. | Android JVM Unit-Tests, Windows `unittest`-Suite |

---

## 4. Siebenstufige Steuerungsprioritäten (`ControlPriorityArbiter`)

Da mehrere Quellen gleichzeitig Bewegungs- oder Kopfkommandos erzeugen können (z. B. Gamepad, Joystick in der App, aktiver Skill, Blickverfolgung, Leerlauf), regelt der deterministische **`ControlPriorityArbiter`** eindeutig, wer Vorrang hat. Eine höhere Stufe unterbricht oder sperrt niedrigere Stufen zuverlässig:

```mermaid
flowchart TD
  P1["Stufe 1 (Höchste): Not-Stopp & Hardware-Schutz (STOPP, robot.stop, robot.rest, Sturz/Überlast)"]
  P2["Stufe 2: Physischer Controller / Hardware-Gamepad (padd, Deadman-Sticks, Start/Select)"]
  P3["Stufe 3: Manuelle App-Teleoperation (Atari-Joystick, direkte Kopf-/Schnabel-/Sitz-Buttons)"]
  P4["Stufe 4: Explizit gestartete Skill-Ausführung & lokale Abläufe (robot.do, Routine-Sequenzen)"]
  P5["Stufe 5: Autonome Spielmodi & aktives Hinterherlaufen (autonomous, laserTrack, soccer, follow.walk)"]
  P6["Stufe 6: Lokale Aufmerksamkeits- & Blickverfolgung (SmoothFaceGazeController → robot.head, walk=false)"]
  P7["Stufe 7 (Niedrigste): Natürliches Leerlauf-Verhalten (idle.enabled – Umsehen, Atmen)"]

  P1 --> P2 --> P3 --> P4 --> P5 --> P6 --> P7
```

**Konkrete Sicherheitsregeln des Arbiters:**
1. **Not-Stopp schlägt alles:** Ein Tipp auf den roten **STOPP**-Button oder ein geschütztes Stopp-Wort (*„Stopp“*, *„Aus“*, *„Bleib“*, *„Not-Aus“*) umgeht jede Warteschlange und jedes KI-Modell, bricht laufende Skills/Abläufe/Tracking sofort ab und sendet `robot.stop` sowie `robot.enable {"on": false, "toggle": false}`.
2. **Mensch vor Automatik:** Greift ein Nutzer am physischen Controller oder in der App-Teleoperation ein, pausieren lokale Blickverfolgung und autonome Modi sofort.
3. **Kein unkontrolliertes Weiterlaufen (Deadman-Prinzip):** Beim Loslassen eines Sticks oder bei Verbindungsabbruch (> 1 s) fallen Bewegungsbefehle sofort auf Null zurück.
4. **Sichere Haltungsprüfung:** Ein Skill mit `entry_pose: "standing"` startet nicht im Sitzen; ein Skill mit `entry_pose: "seated"` (z. B. `backwards-scoot`) startet nicht im Stehen.

---

## 5. Vorbereitung für KI-Module: Strikte Tool-Grenze

Die Companion-Apps integrieren lokale (z. B. on-device LiteRT-LM / Gemma 4, lokale LAN-Server) und optionale Cloud-KI-Modelle (z. B. Gemini Live 1, OpenAI Realtime) über eine **harte, unveränderliche Sicherheits- und Tool-Grenze**:

- **Kein direkter Motorzugriff:** Ein KI-Modell erzeugt niemals rohe Servo-Winkel, eigene TCP-Pakete oder beliebige JSON-RPC-Aufrufe.
- **Kein Shell- oder Dateisystem-Zugriff:** KI-Module haben keinerlei Zugriff auf SSH, `robotctl`, `robotd.toml` oder lokale Systembefehle.
- **Ausschließlich typisierte, freigegebene Werkzeuge (Allowlist):** KI-Anfragen werden ausschließlich über eng definierte Werkzeuge wie `duck_move`, `duck_posture`, `duck_head`, `duck_sound`, `duck_flashlight`, `duck_search_and_go`, `duck_recognize_person` und `duck_stop` an die Fachschicht übergeben.
- **Deterministische Prüfung vor Ausführung:** Jeder Tool-Aufruf durchläuft denselben `SafetyGatekeeper` und `ControlPriorityArbiter` wie Nutzereingaben. Unbekannte Parameter, fehlende Freigaben oder ungültige Wertebereiche werden deterministisch abgelehnt und als strukturierte `toolResponse` an das Modell zurückgemeldet.
- **Quellentrennung (`source`-Prüfung):** Texte aus `llm_output`, `camera_ocr`, `duck_echo` oder `background_speech` können laut `shared/contract/test_vectors.json` niemals privilegierte Sprach-Direktbefehle auslösen.
- **Erweiterbarkeit für v3+ Skills:** Künftige KI-Module können die **Skill Registry** nur lesend abfragen und dürfen ausschließlich bereits geprüfte, vom Nutzer installierte Skills über `Skill Execution` anfordern – niemals eigenmächtig neue Policies herunterladen, installieren oder `policy.allow_community` aktivieren.
