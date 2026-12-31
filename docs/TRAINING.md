# RL-Training eigener Microduck-Policies – Analyse & Praxis-Leitfaden

Dieses Dokument analysiert das offizielle Trainings-Repository **`pollen-robotics/microduck_rl`**, bewertet ehrlich die Ausführungsmöglichkeiten auf **Windows ARM64 mit NVIDIA RTX Spark** und beschreibt die zwingende Export-Pipeline bis zum sicheren Einsatz auf deiner Microduck.

---

## 1. Technische Analyse von `pollen-robotics/microduck_rl`

Das offizielle Reinforcement-Learning-Framework von Pollen Robotics trainiert robuste 50-Hz-Steuerungs-Policies im Simulations-zu-Realität-Verfahren (Sim-to-Real) für die Microduck (~25 cm hoch, ~800 g, 14 bzw. 15 Dynamixel-XL330-Servos):

| Baustein | Verifizierte Version / Komponente | Aufgabe im Trainings-Stack |
|---|---|---|
| **Python-Laufzeit** | **Python 3.12** (verwaltet via `uv`) | Vorgegebene Laufzeitumgebung von `microduck_rl`. |
| **Simulations-Engine** | **`mjlab==1.3.0`** + **`warp-lang==1.12.0`** | GPU-beschleunigte MuJoCo-Warp-Simulation für tausende parallele Enten-Instanzen mit **50 Hz** Steuerungsfrequenz. |
| **RL-Algorithmus** | **PPO** (Proximal Policy Optimization über `rsl_rl`) | Trainiert Akteur-/Kritiker-Netze mit laufender Eingangsnormalisierung (`EmpiricalNormalization`). |
| **Aktuator-Physik (`bam`)** | **`bam`** (*Better Actuator Models*, M6-Modell für Dynamixel XL330) | Bildet reale Servo-Physik statt idealer PD-Regler ab: Spannungsregelung, Gegen-EMK (Back-EMF), Reibungs-Domain-Randomization, Getriebespiel (Backlash) und Akkuspannungsabfall (Voltage Sag). |
| **Layout-Vertrag** | `src/mjlab_microduck/layout.py` | Definiert verbindliche Beobachtungs- und Aktionsvektoren: **`61 → 14`** (Standard-Familie, `model_api: 1/2`) bzw. **`65 → 15`** (`mouth-v1`, `model_api: 3`). |
| **Remote-Ausführung** | `--hf-jobs` (`train_cli.py` / `hf_jobs.py`) | Optionale CLI-Anbindung, um Trainingsläufe bei Bedarf manuell auf **Hugging Face Jobs** (verwaltete Cloud-GPUs) zu starten. |

---

## 2. Ehrliche Bewertung: Windows ARM64 + NVIDIA RTX Spark

Auf einem **Windows-ARM64-System mit NVIDIA RTX Spark** (6144-Core-Blackwell-GPU) ist eine ehrliche Trennung zwischen **nativ unterstützten Aufgaben** und dem **CUDA-Simulations-Stack** entscheidend:

### Was nativ unter Windows ARM64 sofort und zuverlässig läuft
- **Microduck Windows Companion v3.0.0** (Python 3.11+, Web-UI, Noise `NNpsk0`, Multi-Duck, Controller-Konfigurator, Skill-Hub).
- **Vollständige ONNX-Validierung & Smoke-Tests** über das native `onnxruntime`-Paket (`float32`-Prüfung, Shape-Prüfung `61→14` / `65→15`, NaN/Inf-Check, Ausgabedifferenz `> 1e-9`).
- **Modell-Import, SHA-256-Pinning, `manifest.json`-Schema-v2-Erstellung** und die Übertragung fertiger `.onnx`-Policies auf die Microduck.
- **Vorbereitung von Trainings-Konfigurationen** und Entwicklung eigener Aufgaben-Skripte.

### Warum `mjlab` / CUDA-Training NICHT nativ auf `win_arm64` läuft
- Die Kernabhängigkeiten **`mjlab==1.3.0`** und **`warp-lang==1.12.0`** erfordern **Python 3.12** sowie einen **Linux-CUDA-Wheel-Stack**.
- Für **`win_arm64`** existieren derzeit **keine nativen CUDA-Wheels für `warp-lang`** (und weite Teile des MuJoCo-Warp-/PyTorch-CUDA-Ökosystems). Ein direkter nativer `uv sync`-/`pip install`-Versuch unter Windows ARM64 scheitert daher an fehlenden Binärpaketen.

### Drei praktikable, ehrliche Wege für eigenes Training

| Weg | Eignung & Voraussetzungen | Kosten & Kontrolle |
|---|---|---|
| **1. WSL2 / Linux-CUDA-Umgebung (lokal)** | Nutzung der lokalen GPU über eine **Linux-CUDA-Umgebung** (WSL2 mit CUDA-Passthrough, sofern passende ARM64-Linux-CUDA-Treiber/-Wheels vorliegen, oder eine Linux-x86_64/ARM64-CUDA-Workstation mit Python 3.12). | **0 € laufende Cloud-Kosten**, volle lokale Kontrolle über Daten und Checkpoints. |
| **2. Manuelles Remote-Training via `--hf-jobs` (optional)** | Wenn lokal kein Linux-CUDA-Stack verfügbar ist, unterstützt `microduck_rl` explizit manuell gestartete Trainingsläufe über **Hugging Face Jobs** (`--hf-jobs`). | **Kostenpflichtige Cloud-Rechenzeit** über dein eigenes Hugging-Face-Konto. |
| **3. Kein RL-Training nötig (Ablaufeditor & Hub-Skills)** | Für die meisten Alltagstricks, Gesten und Choreografien genügt der **visuelle Ablaufeditor** (`docs/CUSTOM_SKILLS.md`) oder ein geprüfter Skill aus dem Skill-Hub (`docs/SKILL_MANAGEMENT.md`). | **0 €**, sofort lauffähig auf Windows ARM64 und Android. |

> **Wichtige Grundregel dieser Companion-Suite:** Microduck Companion startet **niemals** automatisch oder im Hintergrund ein kostenpflichtiges Cloud-Training! Ein `--hf-jobs`-Lauf erfolgt ausschließlich manuell durch dich auf der Kommandozeile mit deinem eigenen Hugging-Face-Account und voller Kostenkontrolle.

---

## 3. Die Export-Pipeline: Warum `EmpiricalNormalization` eingebacken sein MUSS

Ein häufiger Fehler beim Training eigener Policies ist der Versuch, einen PyTorch-Checkpoint (`.pt`) mit einem eigenen Skript direkt nach `.onnx` zu konvertieren. **Das führt auf echter Microduck-Hardware nahezu garantiert zum sofortigen Sturz oder gefährlichen Zuckungen.**

### Der Grund: Eingebackene Normalisierung (`actor(normalizer(obs))`)
1. Während des PPO-Trainings in `microduck_rl` werden alle Eingangs-Beobachtungen (`obs`, Länge `61` bzw. `65`) laufend durch ein **`EmpiricalNormalization`**-Modul (laufender Mittelwert & Standardabweichung, `obs_normalization=True`) skaliert.
2. Der On-Robot-Daemon `robotd` füttert das `.onnx`-Modell im 50-Hz-Betrieb jedoch mit **unnormalisierten Roh-Beobachtungen** (Gelenkwinkel, Geschwindigkeiten, IMU-Werte, Kommandovektor).
3. Deshalb verpackt das offizielle Export-Skript **`scripts/export.py`** (`runner.export_policy_to_onnx()`) Normalisierer und Akteur-Netz untrennbar in **einen einzigen ONNX-Graphen**:
   ```text
   obs (float32[1, 61] oder float32[1, 65])
     ──▶ EmpiricalNormalization (eingebackene Mittelwerte & Varianzen)
     ──▶ Actor-Netz (MLP / optional LSTM)
     ──▶ action (float32[1, 14] oder float32[1, 15])
   ```
4. Fehlt die eingebackene Normalisierung, sieht das Netz Werte außerhalb seines Trainingsbereichs und erzeugt unvorhersehbare Motorziele.

### Empfohlener Export- und Prüf-Workflow

1. **Offizieller Export in der Trainingsumgebung (Linux/WSL2 mit Python 3.12):**
   ```bash
   uv run scripts/export.py <Task-ID> --wandb-run-path <entity/project/run_id>
   ```
   *(Beispiel-Task-IDs aus `microduck_rl`, z. B. `Mjlab-Velocity-Flat-MicroDuck` oder eigene definierte Tasks.)*
2. **Paket schnüren (nur erlaubte Dateien!):**
   - Lege einen sauberen Zielordner an mit:
     - der exportierten `.onnx`-Datei (≤ 25 MB, `float32`),
     - einer vollständigen `manifest.json` nach **Schema v2** (`schema_version: 2`, `model_api`, `obs_len`, `action_len`, `entry_pose`, `kind`, `command`-Grenzen),
     - optional einer `SHA256SUMS`-Datei und einem kurzen Vorschauvideo (`media/preview.mp4`).
   - Entferne `.pt`-Checkpoints und `.py`-Hilfsskripte aus dem Distributionsordner (sie werden ohnehin von der Sicherheits-Blacklist blockiert).
3. **Prüfung & Installation in der Microduck Companion App (Windows ARM64 oder Android):**
   - Importiere das Paket über **Skills → Eigenes Modell importieren**.
   - Die App prüft automatisch Shape (`61→14` vs. `65→15`), `model_api`-Kompatibilität mit der verbundenen Ente, `float32`-Typen, NaN/Inf-Freiheit und den ONNX-Smoke-Test (`diff > 1e-9`).
   - Übertrage den Skill auf die Ente und teste ihn **erstmals auf freier, weicher Unterlage mit griffbereitem Controller (`−` für 2 s = `robot.rest`) und rotem `STOPP`-Button in der App**.
