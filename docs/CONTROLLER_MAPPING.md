# Controller-Belegung & Bedienungsanleitung – Microduck v3.0.0

Diese Referenz dokumentiert die **vollständige, in `padd/src/main.rs` verifizierte Tastenbelegung** des mitgelieferten **Nintendo Switch Pro Controllers** (Standard-Layout) sowie die logische Zuordnung für **Xbox-Controller** und den Daemon `padd`.

Alle Angaben entsprechen der verbindlichen Spezifikation in `shared/contract/controller_spec.json` und stehen auch in beiden Companion-Apps (Android & Windows) als interaktive Vektor-Illustration inklusive 14 Offline-Kurzanleitungen zur Verfügung.

> **Wichtiger Hinweis zu A/B und X/Y:** Auf dem mitgelieferten Nintendo Switch Pro Controller sind die physischen Buchstaben **A/B** und **X/Y** gegenüber einem Xbox-Layout vertauscht. Die Software auf der Ente (`padd`) orientiert sich an der **physischen Position** (Unten = `a`, Rechts = `b`, Links = `x`, Oben = `y`). In der App kannst du jederzeit zwischen **Nintendo-Aufdruck** und **Xbox-Layout** umschalten.

---

## 1. Vollständige Tastentabelle (Switch Pro vs. Xbox vs. `padd`)

### A. Umbelegbare Aktionstasten (6 One-Shot-Tasten via `pad.bind`)

| Physische Position | Switch Pro Aufdruck | Xbox-Layout | Logischer `padd`-Key | Standard-Skill | Verhalten & Hinweise |
|---|---|---|---|---|---|
| **Unten (South)** | **B** | **A** | `a` | `sit_toggle` | Wechselt zwischen **Sitzen und Stehen** (bei aktiver Policy). Im Rollermodus (`mode=roller`) ohne Funktion. |
| **Rechts (East)** | **A** | **B** | `b` | `ground_pick` | **Vom Boden aufheben (Greifen):** Ente beugt sich vor, schließt den Schnabel um den Gegenstand und richtet sich auf. Im Rollermodus: Ducken. **Zum Loslassen danach `ZL` oder `ZR` antippen!** |
| **Links (West)** | **Y** | **X** | `x` | *(leer)* | **Freie Skill-Taste** – ideal für eigene oder Community-Skills (z. B. `polite-bow`, `kick_left`). Beim Gedrückthalten wird der Skill automatisch erneut gesendet (geeignet für verkettbare Skills). |
| **Oben (North)** | **X** | **Y** | `y` | `excited` | Spielt die Emotion **„Freuen“ (`excited`)** inkl. Kopf-, Körper-, Schnabelbewegung und Entenstimme. |
| **Schulter links** | **L** | **LB** | `lb` | `yes` | Spielt **„Ja / Zustimmen“ (`yes`)**. Im **Fußballmodus** stattdessen linker Tritt (`kick_left`). |
| **Schulter rechts** | **R** | **RB** | `rb` | `no` | Spielt **„Nein / Verneinen“ (`no`)**. Im **Fußballmodus** stattdessen rechter Tritt (`kick_right`). |

### B. Feste & sicherheitsgeschützte Tasten (nicht umbelegbar)

| Bedienelement | Switch Pro Aufdruck | Xbox-Layout | Logischer Key | Kurzer Druck (Tap) | Langer Druck (Hold) |
|---|---|---|---|---|---|
| **Trigger links** | **ZL** | **LT** | `lt` | Öffnet den Schnabel stufenlos proportional zum Druck (auch zum **Loslassen** nach `ground_pick`). | Hält den Schnabel offen + spielt den **„Wheee“**-Laut solange gedrückt. |
| **Trigger rechts** | **ZR** | **RT** | `rt` | Öffnet den Schnabel stufenlos + **Quaken** (auch zum **Loslassen** nach `ground_pick`). | Hält den Schnabel weit geöffnet. |
| **Start / Plus** | **`+`** | **Menu / Start** | `start` | **1. Druck:** Motoren an & 2-s-Rampe in Grund-/Sitzposition. **2. Druck:** Aufstehen & Lauf-Policy aktivieren. **Jeder weitere Druck:** Policy ein-/ausschalten. | **1,5 s halten:** Fährt sofort in die neutrale **Grundposition (Home-Pose)**; Motoren bleiben steif, Lauf-Policy aus. |
| **Select / Minus** | **`−`** | **View / Select** | `select` | **Absichtlich ohne Funktion** (Schutz vor versehentlichem Antippen). | **2 s halten:** `robot.rest` – Ente setzt sich ab, Motoren aus & **Servos starten neu** (löst auch Motor-Überlast!).<br>**4 s halten:** `robot.shutdown` – Ente setzt sich ab und fährt komplett herunter. |
| **Home** | **Home (Haus)** | **Xbox / Guide** | `home` | **< 1 s antippen (wirkt beim Loslassen):** Schaltet das **Gesichtslicht** ein/aus (`robot.flashlight toggle`) und weckt einen gekoppelten Controller auf. | **≥ 1 s halten:** Keine Roboteraktion (schaltet den Controller selbst aus, ohne das Licht umzuschalten). |
| **Sync (Oberseite)** | **Sync** (neben USB-C) | **Sync** | `sync` | Ohne Wirkung. | Gedrückt halten, bis die Spieler-LEDs hin- und herlaufen (Pro Controller) bzw. schnell blinken (Xbox) → danach in der App **Controller koppeln** (`pad.pair`) oder NFC-Tag `microduck_gamepad_pairing` an den Kopf halten. |
| **Steuerkreuz (D-Pad)** | **Links / Oben / Rechts / Unten** | **D-Pad** | `dpad_*` | Wählt direkt einen der **4 Bewegungsmodi** (siehe Abschnitt 2). | Wie kurzer Druck (direkte Moduswahl). |
| **Joysticks** | **Linker / Rechter Stick** | **LS / RS** | `left_stick` / `right_stick` | Modusabhängige Steuerung (siehe Abschnitt 2). **Deadman-Prinzip:** Loslassen stoppt sofort. | Kontinuierliches Steuern solange ausgelenkt. |

### C. Ungenutzte Tasten am Switch Pro Controller

Die folgenden physischen Tasten sind in `padd` **bewusst nicht belegt** und lösen keinerlei Roboteraktion aus:

| Taste | Switch Pro Aufdruck | Status in `padd` |
|---|---|---|
| **L3** | Linken Joystick eindrücken | **Ungenutzt** (keine Funktion) |
| **R3** | Rechten Joystick eindrücken | **Ungenutzt** (keine Funktion) |
| **Capture** | Quadratische Aufnahme-Taste (links unter `−`) | **Ungenutzt** (keine Funktion) |

---

## 2. Die 4 Steuerkreuz-Modi & exakte Stick-Achsen

Das Steuerkreuz (D-Pad) bestimmt, was die beiden Joysticks steuern. Nach dem Einschalten startet die Ente immer im Modus **Gehen (Steuerkreuz Links)**.

| Steuerkreuz | Modus (`id`) | Körper bewegt sich? | Kopf bewegt sich? | Linker Joystick (Hoch / Runter / Links / Rechts) | Rechter Joystick (Hoch / Runter / Links / Rechts) | Besonderheiten |
|---|---|---|---|---|---|---|
| **Links** | **Gehen** (`move`, Standard) | Ja | Nein (Leerlauf-Umsehen aktiv) | **Hoch:** Vorwärts gehen<br>**Runter:** Rückwärts gehen<br>**Links:** Seitwärts links<br>**Rechts:** Seitwärts rechts | **Hoch / Runter:** Keine Funktion<br>**Links:** Auf der Stelle links drehen<br>**Rechts:** Auf der Stelle rechts drehen | Zentriert den Kopf beim Aktivieren wieder geradeaus. Voraussetzung: stehend, Policy aktiv. |
| **Oben** | **Nur Kopf** (`head`) | Nein | Ja | **Hoch:** Kopf hoch (Pitch)<br>**Runter:** Kopf runter (Pitch)<br>**Links:** Kopf links drehen (Yaw)<br>**Rechts:** Kopf rechts drehen (Yaw) | **Hoch:** Hals vor/hoch neigen (Neck Pitch)<br>**Runter:** Hals zurück/runter (Neck Pitch)<br>**Links:** Kopf links schief legen (Roll)<br>**Rechts:** Kopf rechts schief legen (Roll) | Funktioniert sowohl **stehend als auch sitzend** (Policy aktiv). |
| **Rechts** | **Gehen + Kopf** (`head_and_move`) | Ja | Ja | **Hoch:** Vorwärts gehen<br>**Runter:** Rückwärts gehen<br>**Links:** Links drehen<br>**Rechts:** Rechts drehen | **Ohne IMU:** Hoch/Runter/Links/Rechts schwenkt den Kopf.<br>**Mit aktivem Controller-IMU:** Beide Sticks bleiben im Geh-Modus; das **Neigen/Drehen des Controllers** lenkt den Kopf! | Erneutes Drücken von **Steuerkreuz Rechts** zentriert bei aktivem IMU sofort den Gyro-Drift! |
| **Unten** | **Körperhaltung + Kopf** (`body_and_head`) | Ja (Haltung am Platz) | Ja | **Hoch:** Aufrichten (höher stehen)<br>**Runter:** In die Knie gehen (ducken)<br>**Links:** Körper nach links lehnen<br>**Rechts:** Körper nach rechts lehnen | **Hoch:** Kopf hoch schauen<br>**Runter:** Kopf runter schauen<br>**Links:** Kopf links schauen<br>**Rechts:** Kopf rechts schauen | Beim Verlassen kehrt der Körper sanft auf Normalhöhe zurück. **Im Fußballmodus** startet Steuerkreuz Unten stattdessen den autonomen Fußball! |

---

## 3. Pro-Controller-IMU-Kopfsteuerung (`[pad_imu_head_control]`)

Der mitgelieferte Switch Pro Controller besitzt eingebaute Bewegungssensoren (Gyroskop/Beschleunigungssensor). Wenn in der Firmware `[pad_imu_head_control]` aktiviert ist (`pad_imu_head_control.enabled = true`, Empfindlichkeit `gain` `0,3–2,0×`, Standard `1,0×`):

1. Schalte mit **Steuerkreuz Rechts** in den Modus **Gehen + Kopf (`head_and_move`)**.
2. Halte den Controller bequem in der neutralen Ausgangsposition.
3. Durch **Neigen und Drehen des gesamten Controllers** lenkst du direkt den Kopf der Microduck, während deine Daumen frei auf den Sticks zum Gehen bleiben.
4. Wandert die Blickmitte leicht weg (Gyro-Drift), drücke einfach erneut **Steuerkreuz Rechts**, um den Nullpunkt sofort neu zu zentrieren.

---

## 4. Gegenstände aufheben (`ground_pick`) & sicher loslassen

1. Stelle sicher, dass die Microduck auf einer ebenen Fläche **steht** und die Lauf-Policy aktiv ist.
2. Platziere einen kleinen, leichten Gegenstand etwa **8–12 cm** direkt vor der Ente.
3. Drücke die rechte Aktionstaste (**Nintendo `A` / Xbox `B`**, logisch `b` → `ground_pick`).
   - Die Ente beugt sich eigenständig nach vorn, fasst mit dem Schnabel zu und richtet sich mit **geschlossenem Schnabel** wieder auf.
   - Du musst den Schnabel vor dem Aufheben **nicht** manuell öffnen.
4. **Loslassen:** Tippe kurz auf den linken Trigger **`ZL`** (`lt`) oder den rechten Trigger **`ZR`** (`rt`) (oder in der App auf *Schnabel öffnen*). Der Schnabel öffnet sich und gibt den Gegenstand frei.

---

## 5. Eigene Tastenbelegung, Profile & Rollback

In beiden Companion-Apps (Android & Windows) kannst du die **6 freien Tasten (`a`, `b`, `x`, `y`, `lb`, `rb`)** bequem ohne Kommandozeile anpassen:

- **Sichere Umbelegung:** Die App liest die aktuelle Belegung über `pad.bindings` aus, bietet ausschließlich kompatible Skills aus der `Skill Registry` an und schreibt Änderungen über `pad.bind`.
- **Schutz kritischer Tasten:** `start`, `select`, `home`, `sync`, das Steuerkreuz, die Joysticks sowie `lt`/`rt` sind als `safety_protected` gesperrt und können nicht versehentlich überschrieben werden.
- **Profile & Backup/Rollback:** Vor jeder Änderung legt die App lokal einen Sicherungspunkt an. Über benannte Controller-Profile kannst du z. B. zwischen *Standard*, *Show-Tricks* und *Fußball* wechseln oder mit einem Klick auf die Werkseinstellung zurücksetzen.
- **Verbindungsabbruch:** Verliert der Controller beim Laufen für mehr als **1 Sekunde** die Bluetooth-Verbindung, meldet sich die Ente mit einem steigenden Quaken und setzt sich automatisch sicher hin. Nach kurzem Druck auf **Home** verbindet sich der Controller wieder; mit **Nintendo `B` / Xbox `A`** steht die Ente wieder auf.
