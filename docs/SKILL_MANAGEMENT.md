# Skill-Verwaltung, Policy-Vertrag & Sicherheitsmodell – Microduck v3.0.0

Microduck v3.0.0 erweitert die Companion-Apps um eine vollständige, sicherheitsgeprüfte **Skill- und Policy-Verwaltung** für offizielle Pollen-Robotics-Policies sowie geprüfte Community-Skills von Hugging Face. Alle Regeln dieses Dokuments sind maschinenlesbar in `shared/contract/policy_contract.json` hinterlegt.

---

## 1. Schnittstellen: Hugging Face Hub API & Roboter-RPC

Die Skill-Verwaltung kombiniert zwei Datenquellen:

1. **Hugging Face Hub API (HTTPS, lesend in der App):**
   - Katalogsuche und Metadatenabruf über `https://huggingface.co/api/models` (mit lokalem Offline-Cache in der App).
   - Vorschau-Auflösung für Videos/Animationen in definierter Reihenfolge:
     1. `media/preview.mp4`
     2. `preview.mp4`
     3. `**/preview*.{mp4,webm,mov}`
     4. `**/*.{mp4,webm,mov}`
     5. `**/*.gif`
2. **Native Roboter-RPCs auf Port `9444` (`btd` / `updaterd` / `robotd`):**
   - `robot.modelApi` – ermittelt die unterstützte Modell-API-Version der Ente (`1`, `2` oder `3`).
   - `robot.skills` – liefert alle aktuell aktiven `built_in[]`- und benutzerdefinierten `skills[]`.
   - `policy.search` / `policy.fetch` / `policy.check` / `policy.install` – offizieller Download- und Installationspfad über `updaterd`.
   - `robot.setSkill` / `robot.removeSkill` – registriert oder entfernt benannte Skills auf der Ente.
   - `robot.do` – führt einen Skill mit optionalem Befehlsvektor (`{"skill": "...", "command": [x, y, z]}`) aus.

---

## 2. `manifest.json` Schema v2

Jedes moderne Microduck-Policy-Paket beschreibt seine Schnittstelle in einer `manifest.json` nach **Schema Version 2** (Referenz: `pollen-robotics/microduck/docs/policy-manifest.md`):

```json
{
  "schema_version": 2,
  "model_api": 1,
  "obs_len": 61,
  "action_len": 14,
  "robot": {
    "model": "microduck",
    "hw_rev": 1,
    "servos": "xl330",
    "control_hz": 50
  },
  "name": "polite-bow",
  "kind": "episodic",
  "duration_s": 4.0,
  "chain": false,
  "entry_pose": "standing",
  "description": "Verbeugt sich aus dem Stand und richtet sich wieder auf.",
  "command": {
    "encoding": "constant",
    "idle": [0, 0, 0]
  }
}
```

**Zentrale Pflicht- und Steuerfelder:**

| Feld | Zulässige Werte | Bedeutung für App & Roboter |
|---|---|---|
| `schema_version` | `2` | Kennzeichnet das aktuelle Manifest-Format. Ältere Community-Repos ohne `manifest.json` werden über Fallback (`preview_metrics.json` + direkte ONNX-Shape-Inspektion) mit deutlichem Hinweis geprüft. |
| `model_api` | `1`, `2`, `3` | Muss `<= robot.modelApi` der verbundenen Ente sein (Kompatibilitäts-Gate). |
| `obs_len` / `action_len` | `61 → 14` oder `65 → 15` | Exakte Ein- und Ausgangsdimensionen des ONNX-Modells (siehe Abschnitt 3). |
| `kind` | `episodic`, `perpetual`, `scripted` | `episodic`: einmaliger Trick mit fester Dauer (`duration_s`); `perpetual`: dauerhafte Bewegung bis Haltedauer/Abbruch (oft mit `unwind`/`unwind_s` zum sanften Zurückkehren); `scripted`: deterministisch geskripteter Ablauf. |
| `entry_pose` | `standing`, `seated` | **Harte Startvoraussetzung:** Ein `seated`-Skill wird im Stehen verweigert, ein `standing`-Skill im Sitzen. |
| `mouth` | optional `"policy"` | Nur bei `mouth-v1` (`65→15`, `model_api >= 3`) zulässig – Policy steuert den Schnabel-Servo direkt. |
| `command` | `encoding: "constant"`, `idle`, `min`/`max` | Definiert optionale Steuerparameter (z. B. Zielkoordinate `[x, y, 0]` beim Greifen) inkl. harter Min/Max-Grenzen. |

---

## 3. Policy-Familien: `61→14` vs. `65→15` (`mouth-v1`)

| Eigenschaft | Standard-Familie (`legacy_61_14`) | Mund-Familie (`mouth_v1_65_15`) |
|---|---|---|
| **Beobachtungen (`obs_len`)** | `61` (`float32`) | `65` (`float32`) |
| **Aktionen (`action_len`)** | `14` (`float32`, ohne Mund-Servo) | `15` (`float32`, inkl. integriertem Mund-Servo) |
| **Layout-Kennung** | Standard (14 DOF) | `mouth-v1` (15 DOF) |
| **Erforderliche `model_api`** | `1` (Feed-Forward) oder `2` (rekurrent / LSTM) | Mindestens **`3`** |
| **Schnabel durch Policy (`mouth: "policy"`)** | **Nicht erlaubt** (Daemon steuert Schnabel separat) | **Erlaubt** (Policy öffnet/schließt Schnabel selbst, z. B. beim Greifen) |
| **Verhalten bei inkompatibler Firmware** | Läuft auf allen unterstützten Firmware-Ständen (`model_api >= 1` bzw. `>= 2`) | Wird auf Enten mit `robot.modelApi < 3` **vor** Download/Installation blockiert mit klarem Hinweis auf erforderliches Firmware-Update. |

---

## 4. Der 12-Schritte-Installationsablauf

Jede Skill-Installation folgt in beiden Companion-Apps (Android & Windows) einem strikten, nachvollziehbaren 12-Schritte-Prozess:

1. **Katalog- & Herkunftsprüfung:** Identifikation des Repos (offiziell `pollen-robotics/*` vs. Community-Autor) und Abruf der Dateiliste über die Hub-API bzw. `policy.search`.
2. **Community-Opt-In-Prüfung:** Stammt das Paket nicht von `pollen-robotics`, prüft die App, ob `policy.allow_community` explizit freigegeben ist (Standard: `false`), und fordert eine bewusste Nutzerbestätigung an.
3. **Dateiendungs-Filter (Whitelist/Blacklist):** Verbotene Dateien (z. B. `.pt`, `.py`, `.sh`, `.so`) werden strikt ignoriert oder als Sicherheitsverstoß markiert; heruntergeladen werden ausschließlich erlaubte Formate.
4. **Größen- und Integritätsprüfung:** Metadaten dürfen maximal **1 MB** (`1.048.576` Bytes), ONNX-Modelle maximal **25 MB** (`26.214.400` Bytes) groß sein. Falls `SHA256SUMS` oder ein gepinnter Hash vorliegt, wird der SHA-256-Hash verifiziert und gepinnt.
5. **Manifest-Analyse (`manifest.json` v2):** Auslesen von `model_api`, `obs_len`, `action_len`, `entry_pose`, `kind`, `mouth`, `command`-Grenzen und `unwind`-Parametern (oder gekennzeichneter Fallback bei älteren Paketen ohne `manifest.json`).
6. **Hardware- & Firmware-Gate (`robot.modelApi`):** Abgleich der Policy-Familie (`61→14` vs. `65→15`) mit der verbundenen Ente. Bei `model_api`-Konflikt sofortiger Abbruch mit Klartext-Erklärung.
7. **Lokaler ONNX-Struktur-Check:** Prüfung aller Eingangs- und Ausgangstensoren über ONNX Runtime: zwingend `float32`, passende Dimensionen (`61→14` oder `65→15`), bei rekurrenten Modellen max. `1.048.576` LSTM-State-Elemente.
8. **Lokaler ONNX-Smoke-Test:** Zwei deterministische Probe-Inferenzen mit unterschiedlichen Eingabevektoren direkt auf Android/Windows: Ausgaben müssen endlich sein (kein `NaN`/`Inf`) und sich um mindestens **`1e-9`** unterscheiden (Ausschluss toter/konstanter Modelle).
9. **Sicherheitszusammenfassung & Nutzerfreigabe:** Anzeige von Herkunft, SHA-256, `entry_pose`, `kind`, Parameterbereichen und ggf. fehlendem Hardware-Test-Vermerk – Installation erfolgt erst nach expliziter Bestätigung.
10. **Übertragung & Fetch auf die Ente:** Ausführung von `policy.fetch` / `policy.check` / `policy.install` über Port `9444`.
11. **Skill-Registrierung & Rücklese-Verifikation:** Registrierung per `robot.setSkill` und anschließende Kontrollabfrage über `robot.skills`, um sicherzustellen, dass der Skill sauber im Verzeichnis der Ente erscheint.
12. **Kein automatischer Start (`never_auto_execute_after_install: true`):** Nach der Installation wird der Skill **niemals** automatisch ausgeführt. Der Nutzer entscheidet selbst, wann er den Skill unter kontrollierten Bedingungen auslöst oder einer Controller-Taste (`x`) zuweist.

---

## 5. Sicherheitsmodell im Detail

| Schutzmechanismus | Verbindliche Regel (`policy_contract.json`) | Zweck |
|---|---|---|
| **Datei-Whitelist** | `.onnx`, `.json`, `.md`, `.txt`, `.mp4`, `.webm`, `.mov`, `.gif`, `.png`, `.jpg`, `.jpeg`, `.webp` | Nur deklarative Daten, Medien und ONNX-Graphen sind zulässig. |
| **Datei-Blacklist** | `.pt`, `.pth`, `.pkl`, `.ckpt`, `.py`, `.sh`, `.bat`, `.cmd`, `.ps1`, `.so`, `.dll`, `.exe`, `.dylib` | Verhindert Deserialisierungs-Angriffe (`pickle`/PyTorch-Checkpoints) und jegliche Code-Ausführung (Python-/Shell-Skripte, native Binaries). |
| **SHA-256-Pinning** | Jedes installierte ONNX-Modell wird mit seinem SHA-256-Fingerabdruck protokolliert und beim erneuten Laden/Installieren geprüft. | Schützt vor stillen Manipulationen oder geänderten Remote-Dateien. |
| **ONNX-Smoke-Test** | `float32`-Zwang, Shape-Match, keine `NaN`/`Inf`, Ausgabedifferenz `> 1e-9`. | Fängt defekte Exporte und falsche Dimensionen bereits vor der Ente ab. |
| **Community-Opt-In** | `policy.allow_community = false` als Werkseinstellung; explizite Sicherheitswarnung vor Aktivierung. | Kein unbemerktes Installieren ungeprüfter Drittanbieter-Policies. |
| **Range-Ablehnung ohne Clamping** | `reject_out_of_range_command: true` – liegt ein Parameter außerhalb von `[command_min, command_max]`, wird der Befehl **strikt abgelehnt** statt still beschnitten. | Verhindert unerwartete Greif- oder Zielbewegungen an der Bereichsgrenze. |
| **Kein Auto-Start** | `never_auto_execute_after_install: true` | Die Ente bewegt sich niemals überraschend unmittelbar nach einer Installation. |

---

## 6. Detail-Bewertung der 4 realen Testkandidaten

Alle vier realen Hugging-Face-Repositories aus `shared/contract/policy_contract.json` wurden gegen den Policy-Vertrag analysiert:

### 1. `fffiloni/microduck-polite-bow-b1d864`
- **Familie & API:** `61 → 14`, `model_api: 1` (Standard-Familie)
- **Typ & Startpose:** `episodic`, `entry_pose: "standing"`
- **Besonderheiten:** Enthält **kein** `manifest.json` (App nutzt kontrollierten Fallback über `preview_metrics.json` und direkte ONNX-Shape-Inspektion). Enthält außerdem `checkpoints/model_final.pt`, das durch die Blacklist **strikt ignoriert** wird.
- **Bewertung:** Kompatibel mit allen Firmware-Versionen (`model_api >= 1`), erfordert Community-Opt-In und expliziten Hinweis auf fehlendes `manifest.json`.

### 2. `RemiFabre/microduck-flamingo-cycle`
- **Familie & API:** `61 → 14`, `model_api: 1`
- **Typ & Startpose:** `perpetual`, `entry_pose: "standing"`
- **Besonderheiten:** Besitzt `manifest.json` Schema v2. Als **Perpetual-Skill** benötigt er eine Haltedauer (`--hold`), den Aktivierungsvektor `command = [1, 1, 0]` sowie ein sauberes Ausleiten über `unwind = [0, 1, 0]`. Die im Repo enthaltene `control.py` wird durch die Sicherheits-Blacklist **strikt ignoriert** und niemals ausgeführt.
- **Bewertung:** Vollständig über die App steuerbar (mit Haltedauer-Regler und sicherem Unwind); Community-Opt-In erforderlich.

### 3. `HannesVonEssen/microduck-backwards-scoot`
- **Familie & API:** `61 → 14`, `model_api: 1`
- **Typ & Startpose:** `perpetual`, **`entry_pose: "seated"`** (nur im Sitzen!)
- **Besonderheiten:** Besitzt `manifest.json` Schema v2, ist **auf echter Hardware getestet (`tested_on_hardware: true`)** und liefert eine `SHA256SUMS`-Datei für direktes Hash-Pinning. Enthaltene `checkpoint.pt`-Dateien werden strikt ignoriert.
- **Bewertung:** Wichtiger Testfall für das Haltungs-Gate: Die App erlaubt den Start **ausschließlich im Sitzen** und verweigert die Ausführung im Stehen.

### 4. `pollen-robotics/microduck-object-grasp-v2`
- **Familie & API:** **`65 → 15` (`mouth-v1`)**, **`model_api: 3`**, `mouth: "policy"`
- **Typ & Startpose:** `episodic`, `entry_pose: "standing"`
- **Besonderheiten:** Offizielle Pollen-Robotics-Policy mit `manifest.json` Schema v2 und dynamischem Zielparameter `command = [x, y, 0]`:
  - Zulässiger Bereich: **`command_min = [0.05, -0.05, 0.0]`**, **`command_max = [0.15, 0.05, 0.0]`** (in Metern vor der Ente).
  - Werte außerhalb dieses Bereichs (z. B. `x = 0.25`) werden von der App **strikt abgelehnt** und niemals still auf `0.15` geklemmt.
- **Bewertung:** Schlüsseltest für das `model_api`-Gate (`>= 3`), die `65→15`-Validierung und die dynamische Parameter-Eingabe mit strikter Range-Prüfung.
