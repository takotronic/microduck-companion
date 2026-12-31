# Eigene Skills, ONNX-Import & visueller Ablaufeditor – Microduck v3.0.0

Du brauchst **keine Programmierkenntnisse**, um deiner Microduck neue Tricks beizubringen – und wenn du eigene neuronale Policies (`.onnx`) trainiert hast, kannst du sie sicher und geprüft importieren. Dieses Dokument erklärt beide Wege sowie den exakten Unterschied zwischen den vier Ausführungsarten.

---

## 1. Die 4 Ausführungsarten im klaren Vergleich

In der Microduck-Welt gibt es vier technisch unterschiedliche Wege, wie ein Verhalten oder Trick ausgeführt wird. Die App kennzeichnet jede Art eindeutig mit einem Badge, damit du immer weißt, wo ein Trick läuft und welche Sicherheitsregeln gelten:

| Ausführungsart | Wo läuft sie? | Typische Beispiele | Erfordert RL-Training? | Technik & Besonderheiten |
|---|---|---|---|---|
| **1. Auf der Ente gespeicherte Skills (Built-in & registrierte Skills)** | Direkt auf der Microduck (`robotd`, 50 Hz) | `sit_toggle`, `ground_pick`, `kick_left`, `kick_right`, installierte Hub-Skills | Nein (vorinstalliert oder aus Hub geladen) | Abruf über `robot.skills`, Start per `robot.do` (auch über physische Controller-Tasten `a, b, x, y, lb, rb` auslösbar). |
| **2. Lokal orchestrierte Abläufe (App-Routinen / Makros)** | In der Companion-App (Android / Windows), sendet sichere Einzel-RPCs | Eigener Trick **„Professor“**, Begrüßungs-Choreografie, Feier-Abfolge | **Nein!** | Erstellt im **visuellen Ablaufeditor**. Verkettet Standard-Kommandos (`robot.head`, `robot.mouth`, `robot.sound`, Pausen, `robot.do`) mit sofortigem `STOPP`-Abbruch zwischen jedem Schritt. |
| **3. Trainierte ONNX-Policies** | Lokal in der App validiert, dann direkt in `robotd` (50 Hz) ausgeführt | `polite-bow`, `flamingo-cycle`, `backwards-scoot`, `object-grasp-v2`, eigene `microduck_rl`-Modelle | **Ja** (PPO in Simulation, siehe `docs/TRAINING.md`) | Neuronales Netz (`61→14` oder `65→15` `mouth-v1`, `float32`) mit eingebackener Normalisierung. Durchläuft zwingend den 12-Schritte-Prüf- und Smoke-Test-Prozess. |
| **4. Emotion-Animationen** | Direkt in der Firmware (`robotd`) | `excited`, `yes`, `no`, `curious`, `happy` | Nein (fest eingebaut) | Koordinierte Kurz-Ausdrücke aus Kopf-, Hals-, Schnabelbewegung und passendem Entenlaut; in der Regel sowohl stehend als auch sitzend sicher abspielbar. |

---

## 2. Eigene Tricks ohne Training: Der visuelle Ablaufeditor

Mit dem **visuellen Ablaufeditor** (auf Android und Windows identisch aufgebaut) stellst du eigene Tricks aus verständlichen, deutschen Aktionsbausteinen zusammen – ohne Code, ohne Shell und ohne maschinelles Lernen.

### Verfügbare Bausteine (sicherheitsgeprüft)
- **Kopf & Blick:** Kopf nach links/rechts drehen (`yaw`), hoch/runter nicken (`pitch`), neugierig schief legen (`roll`), Hals neigen (`neck_pitch`) oder zurück in Neutralposition.
- **Schnabel & Stimme:** Schnabel öffnen/schließen (`robot.mouth`), eingebaute Entenlaute (`quack`, `inquire`, `chirp`, `happy`).
- **Haltung & eingebaute Aktionen:** Eingebaute Emotionen (`yes`, `no`, `excited`) oder geprüfte Skills (nur wenn die aktuelle Haltung zur `entry_pose` passt).
- **Timing:** Definierte Pausen (z. B. `300 ms` – `2000 ms`) für natürliches Schauspiel-Timing.

### Konkretes Praxisbeispiel: Der Trick „Professor“

Ziel: Wenn du **„Professor“** sagst oder in der App auf den Trick tippst, schaut dich die Microduck nachdenklich an, legt den Kopf schief, gibt ein fragendes Geräusch von sich, nickt zustimmend und kehrt entspannt in die Mitte zurück.

| Schritt | Baustein im Ablaufeditor | Konkrete Aktion / RPC | Dauer / Pause |
|---|---|---|---|
| **1** | **Kopf schief legen** | `robot.head` (leichte Roll-Neigung nach rechts, Kopf leicht angehoben `head_pitch < 0`) | `450 ms` |
| **2** | **Fragender Entenlaut** | `robot.sound` (`inquire`) + kurzer Schnabel-Impuls (`robot.mouth`) | `500 ms` |
| **3** | **Nachdenk-Pause** | Warten | `600 ms` |
| **4** | **Zustimmend nicken** | Emotion `yes` (bzw. kontrollierte `head_pitch`-Nicksequenz) | `700 ms` |
| **5** | **Zurück in Mitte** | `robot.head` auf Neutralposition `[0, 0, 0, 0]`, Schnabel schließen (`0.0`) | `400 ms` |

- **Auslösen:** Per 1-Tap im Skill-/Routinen-Bereich oder per Sprachauslöser (*„Wenn ich Professor sage, …“*).
- **Sicherheit:** Läuft lokal in der App über den `ControlPriorityArbiter` (Stufe 4). Ein Tipp auf **STOPP** oder ein Griff zum physischen Controller bricht den Ablauf sofort ab und fährt Kopf und Schnabel sicher zurück.
- **Synchronisierung:** Lokale Abläufe (Routinen) lassen sich über das verschlüsselte `.mduck`-Format (AES-256-GCM) sicher zwischen Android und Windows synchronisieren.

---

## 3. Geführter Import eigener ONNX-Modelle & Manifest-Pakete

Wenn du selbst eine Policy mit `pollen-robotics/microduck_rl` trainiert oder ein lokales Skill-Paket erhalten hast, führt dich der Import-Assistent Schritt für Schritt durch Validierung und Installation.

### A. Import unter Windows
1. Öffne in der Desktop-Web-UI den Bereich **Skills → Eigenes Modell importieren**.
2. Wähle über den lokalen Dateidialog entweder:
   - eine einzelne **`.onnx`-Datei** (die App fragt dann interaktiv nach Name, `entry_pose`, `kind` und ggf. `command`-Grenzen und erzeugt ein gültiges `manifest.json` Schema v2), **oder**
   - einen **Paket-Ordner / ein Manifest-Paket** mit `manifest.json` + `.onnx` (und optionaler `preview.mp4` / `SHA256SUMS`).
3. Die Windows-App prüft das Modell sofort nativ über das lokale Python-`onnxruntime`-Paket (inklusive Shape-, Typ- und Smoke-Test) und berechnet den SHA-256-Fingerabdruck.

### B. Import unter Android (Storage Access Framework / SAF)
1. Öffne in der Android-App **Skills → Eigenes Modell importieren**.
2. Die App öffnet den systemeigenen **Android-Dateiwähler (Storage Access Framework / SAF)** – es sind **keine** breiten Speicherberechtigungen (`MANAGE_EXTERNAL_STORAGE`) erforderlich.
3. Wähle deine `.onnx`-Datei (und optional `manifest.json` bzw. ein Paketverzeichnis via `ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`).
4. Die App kopiert ausschließlich erlaubte Dateien in ihren privaten Zwischenspeicher, validiert das Modell lokal mit `onnxruntime-android`, zeigt das vollständige Prüfergebnis an und fragt erst danach um Bestätigung zur Übertragung an die Ente.

---

## 4. Strikte Abweisungskriterien beim Import

Sowohl unter Windows als auch unter Android wird ein lokales Modell oder Paket **automatisch und mit verständlicher deutscher Begründung abgewiesen**, sobald eines der folgenden Kriterien aus `shared/contract/policy_contract.json` verletzt ist:

| # | Abweisungskriterium | Begründung & Abhilfe |
|---|---|---|
| 1 | **Verbotene Dateiendung** (`.pt`, `.pth`, `.pkl`, `.ckpt`, `.py`, `.sh`, `.bat`, `.cmd`, `.ps1`, `.so`, `.dll`, `.exe`, `.dylib`) | Sicherheitsrisiko (Code-Ausführung / Pickle-Deserialisierung). Rohe PyTorch-Checkpoints müssen zuerst offiziell nach `.onnx` exportiert werden (siehe `docs/TRAINING.md`). |
| 2 | **Größenlimit überschritten** | Metadaten > **1 MB** (`1.048.576` B) oder `.onnx` > **25 MB** (`26.214.400` B). Prüfe den Export auf versehentlich mitgespeicherte Trainingsgewichte. |
| 3 | **Ungültiger Datentyp** | Alle Ein- und Ausgangstensoren müssen strikt **`float32`** sein (`require_float32_tensors: true`). |
| 4 | **Unbekannte Tensor-Form (Shape)** | Nur **`61 → 14`** (Standard-Familie) oder **`65 → 15`** (`mouth-v1`) sind zulässig. Andere Dimensionen passen nicht zur Microduck-Kinematik. |
| 5 | **Inkompatible `model_api`** | Ein `65→15`-Modell (`model_api: 3`) oder `mouth: "policy"` wird abgewiesen, wenn die verbundene Ente nur `robot.modelApi < 3` meldet. |
| 6 | **Zu großer LSTM-Zustand** | Bei rekurrenten Modellen (`model_api: 2`) übersteigen die Hidden-/Cell-State-Elemente das Limit von `1.048.576`. |
| 7 | **Fehlgeschlagener ONNX-Smoke-Test** | Ausgabe enthält `NaN` oder `Inf`, oder zwei unterschiedliche Test-Eingaben erzeugen eine Differenz `<= 1e-9` (totes/konstantes Netz). |
| 8 | **Ungültige Manifest-Werte** | `entry_pose` ist weder `"standing"` noch `"seated"`, `kind` ist nicht in `["episodic", "perpetual", "scripted"]`, oder `command.encoding` weicht bei generischen Skills von `"constant"` ab. |
| 9 | **Parameter außerhalb des Bereichs** | Vorgabewerte oder Zielkoordinaten liegen außerhalb `[command_min, command_max]` – strikte Ablehnung ohne stilles Clamping. |
| 10 | **SHA-256-Abweichung** | Falls eine `SHA256SUMS`-Datei beiliegt und nicht zum berechneten Hash der `.onnx`-Datei passt, wird der Import sofort gestoppt. |

> **Wichtiger Hinweis zur Normalisierung:** Achte bei selbst trainierten Policies darauf, dass der Export über `scripts/export.py` aus `microduck_rl` erfolgt ist, damit `EmpiricalNormalization` im ONNX-Graphen eingebacken ist. Ein manuell aus `.pt` konvertiertes Modell kann zwar formal `61→14` besitzen, führt aber auf echter Hardware zu unbrauchbaren Motorbefehlen (Details in `docs/TRAINING.md`).
