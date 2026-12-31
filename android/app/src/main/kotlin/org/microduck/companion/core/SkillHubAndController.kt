/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

// =================================================================================================
// 1. Offline Controller Specification (Pollen Robotics Microduck padd + Switch Pro / Xbox)
// =================================================================================================

enum class ControllerLayoutMode(val wireName: String, val labelDe: String) {
  NINTENDO_PRO("nintendo_pro", "Mitgelieferter Pro-Controller (Nintendo-Aufdruck)"),
  XBOX("xbox", "Xbox / Standard-Layout (logische padd-Namen)"),
}

enum class ControllerViewMode(val wireName: String, val labelDe: String) {
  FRONT("front", "Vorderseite"),
  TOP("top", "Oberseite / Schultertasten"),
  DETAIL("detail", "Detailansicht"),
}

enum class ControllerDpadMode(
  val id: String,
  val dpadDirection: String,
  val titleDe: String,
  val shortDe: String,
  val descriptionDe: String,
  val leftStickUpDe: String,
  val leftStickDownDe: String,
  val leftStickLeftDe: String,
  val leftStickRightDe: String,
  val rightStickUpDe: String,
  val rightStickDownDe: String,
  val rightStickLeftDe: String,
  val rightStickRightDe: String,
  val bodyMoves: Boolean,
  val headMoves: Boolean,
  val idleLookAround: Boolean,
  val requiredPoseDe: String,
  val imuNoteDe: String? = null,
) {
  MOVE(
    id = "move",
    dpadDirection = "left",
    titleDe = "Gehen (Standard)",
    shortDe = "Steuerkreuz Links · Laufen & Drehen",
    descriptionDe = "Der Startmodus nach dem Einschalten. Der linke Stick lässt die Ente vorwärts, rückwärts und seitwärts gehen, der rechte Stick dreht sie auf der Stelle.",
    leftStickUpDe = "Vorwärts gehen",
    leftStickDownDe = "Rückwärts gehen",
    leftStickLeftDe = "Seitwärts nach links",
    leftStickRightDe = "Seitwärts nach rechts",
    rightStickUpDe = "Keine Funktion",
    rightStickDownDe = "Keine Funktion",
    rightStickLeftDe = "Nach links drehen",
    rightStickRightDe = "Nach rechts drehen",
    bodyMoves = true,
    headMoves = false,
    idleLookAround = true,
    requiredPoseDe = "Stehend (Motor-Policy aktiv)",
  ),
  HEAD(
    id = "head",
    dpadDirection = "up",
    titleDe = "Nur Kopf",
    shortDe = "Steuerkreuz Oben · Kopf & Hals",
    descriptionDe = "Der Körper bleibt ruhig stehen. Beide Sticks steuern Kopf und Hals frei – ideal zum Umsehen, Nicken und Neigen.",
    leftStickUpDe = "Kopf nach oben (Nicken hoch)",
    leftStickDownDe = "Kopf nach unten (Nicken runter)",
    leftStickLeftDe = "Kopf nach links drehen (Yaw)",
    leftStickRightDe = "Kopf nach rechts drehen (Yaw)",
    rightStickUpDe = "Hals nach vorn/oben neigen (Neck Pitch)",
    rightStickDownDe = "Hals zurück/unten neigen (Neck Pitch)",
    rightStickLeftDe = "Kopf nach links schief legen (Roll)",
    rightStickRightDe = "Kopf nach rechts schief legen (Roll)",
    bodyMoves = false,
    headMoves = true,
    idleLookAround = false,
    requiredPoseDe = "Stehend oder sitzend (Policy aktiv)",
  ),
  HEAD_AND_MOVE(
    id = "head_and_move",
    dpadDirection = "right",
    titleDe = "Gehen + Kopf",
    shortDe = "Steuerkreuz Rechts · Gleichzeitig laufen & schauen",
    descriptionDe = "Linker Stick geht vor/zurück und dreht, rechter Stick lenkt den Kopf. Mit aktiviertem Pro-Controller-IMU steuert das Neigen des Controllers den Kopf – erneutes Drücken zentriert den Gyro!",
    leftStickUpDe = "Vorwärts gehen",
    leftStickDownDe = "Rückwärts gehen",
    leftStickLeftDe = "Nach links drehen",
    leftStickRightDe = "Nach rechts drehen",
    rightStickUpDe = "Kopf nach oben schauen (ohne IMU)",
    rightStickDownDe = "Kopf nach unten schauen (ohne IMU)",
    rightStickLeftDe = "Kopf nach links schauen (ohne IMU)",
    rightStickRightDe = "Kopf nach rechts schauen (ohne IMU)",
    bodyMoves = true,
    headMoves = true,
    idleLookAround = false,
    requiredPoseDe = "Stehend (Motor-Policy aktiv)",
    imuNoteDe = "Bei aktivem [pad_imu_head_control] neigst/drehst du einfach den gesamten Controller für den Kopf; beide Sticks bleiben im Geh-Modus.",
  ),
  BODY_AND_HEAD(
    id = "body_and_head",
    dpadDirection = "down",
    titleDe = "Körperhaltung + Kopf",
    shortDe = "Steuerkreuz Unten · Haltung, Knie & Lehnen",
    descriptionDe = "Die Ente läuft nicht, sondern richtet sich auf, geht in die Knie oder lehnt sich seitwärts. Rechter Stick steuert den Kopf. Im Fußballmodus startet diese Taste stattdessen den autonomen Fußball!",
    leftStickUpDe = "Aufrichten (höher stehen)",
    leftStickDownDe = "In die Knie gehen (ducken)",
    leftStickLeftDe = "Körper nach links lehnen",
    leftStickRightDe = "Körper nach rechts lehnen",
    rightStickUpDe = "Kopf nach oben schauen",
    rightStickDownDe = "Kopf nach unten schauen",
    rightStickLeftDe = "Kopf nach links schauen",
    rightStickRightDe = "Kopf nach rechts schauen",
    bodyMoves = true,
    headMoves = true,
    idleLookAround = false,
    requiredPoseDe = "Stehend (Motor-Policy aktiv)",
  ),
}

data class ControllerControlInfo(
  val id: String,
  val logicalKey: String,
  val nintendoLabel: String,
  val xboxLabel: String,
  val view: ControllerViewMode,
  val bindable: Boolean,
  val safetyProtected: Boolean,
  val defaultSkill: String,
  val titleDe: String,
  val shortPressDe: String,
  val longPressDe: String,
  val requiredPoseDe: String,
  val combosDe: String,
) {
  fun labelFor(layout: ControllerLayoutMode): String =
    if (layout == ControllerLayoutMode.NINTENDO_PRO) nintendoLabel else xboxLabel
}

data class ControllerGuide(
  val id: String,
  val titleDe: String,
  val stepsDe: List<String>,
)

/**
 * Complete offline controller catalog mirroring `shared/contract/controller_spec.json`
 * (18 hardware controls, 4 D-pad modes, 14 quick guides).
 */
object ControllerSpecCatalog {
  val modes: List<ControllerDpadMode> = ControllerDpadMode.entries

  val controls: List<ControllerControlInfo> = listOf(
    ControllerControlInfo(
      id = "south",
      logicalKey = "a",
      nintendoLabel = "B (unten)",
      xboxLabel = "A (unten)",
      view = ControllerViewMode.FRONT,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "sit_toggle",
      titleDe = "Hinsetzen / Aufstehen",
      shortPressDe = "Wechselt zwischen Sitzen und Stehen (Standard: sit_toggle).",
      longPressDe = "Keine gesonderte Langdruck-Funktion.",
      requiredPoseDe = "Stehend (zum Hinsetzen) oder sitzend (zum Aufstehen) bei aktiver Policy.",
      combosDe = "Im Rollermodus (mode=roller) ohne Funktion.",
    ),
    ControllerControlInfo(
      id = "east",
      logicalKey = "b",
      nintendoLabel = "A (rechts)",
      xboxLabel = "B (rechts)",
      view = ControllerViewMode.FRONT,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "ground_pick",
      titleDe = "Vom Boden aufheben (Greifen)",
      shortPressDe = "Startet ground_pick: Ente beugt sich zum Boden, fasst mit dem Schnabel zu und richtet sich wieder auf. Im Rollermodus: Ducken.",
      longPressDe = "Keine gesonderte Langdruck-Funktion.",
      requiredPoseDe = "Stehend (Policy aktiv, ebene Fläche). Zum Loslassen danach ZL oder ZR drücken.",
      combosDe = "Schnabel wieder öffnen: ZL (LT) oder ZR (RT) antippen.",
    ),
    ControllerControlInfo(
      id = "west",
      logicalKey = "x",
      nintendoLabel = "Y (links)",
      xboxLabel = "X (links)",
      view = ControllerViewMode.FRONT,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "",
      titleDe = "Freie Skill-Taste (Standard: leer)",
      shortPressDe = "Standardmäßig unbelegt – der ideale Platz für eigene oder Community-Skills (z. B. polite-bow, kick_left).",
      longPressDe = "Wird beim Gedrückthalten automatisch erneut gesendet (ideal für verkettbare Skills wie Roulade oder Emotionen).",
      requiredPoseDe = "Abhängig vom zugewiesenen Skill (standing oder seated).",
      combosDe = "Konfigurierbar über Controller-Konfigurator (pad.bind x <skill>).",
    ),
    ControllerControlInfo(
      id = "north",
      logicalKey = "y",
      nintendoLabel = "X (oben)",
      xboxLabel = "Y (oben)",
      view = ControllerViewMode.FRONT,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "excited",
      titleDe = "Freuen (Emotion: excited)",
      shortPressDe = "Spielt die Emotion „excited“ (Kopf-, Körper- & Schnabelanimation + Entenstimme).",
      longPressDe = "Keine gesonderte Langdruck-Funktion.",
      requiredPoseDe = "Stehend oder sitzend (Policy aktiv).",
      combosDe = "Konfigurierbar über pad.bind y <skill>.",
    ),
    ControllerControlInfo(
      id = "lb",
      logicalKey = "lb",
      nintendoLabel = "L (Schulter links)",
      xboxLabel = "LB (Schulter links)",
      view = ControllerViewMode.TOP,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "yes",
      titleDe = "Zustimmen / Ja (Fußball: Linker Kick)",
      shortPressDe = "Spielt die Emotion „yes“ (Nicken + Stimme). Im Fußballmodus tritt die Ente stattdessen mit dem linken Fuß (kick_left).",
      longPressDe = "Keine gesonderte Langdruck-Funktion.",
      requiredPoseDe = "Stehend oder sitzend (im Fußballmodus stehend).",
      combosDe = "Konfigurierbar über pad.bind lb <skill>.",
    ),
    ControllerControlInfo(
      id = "rb",
      logicalKey = "rb",
      nintendoLabel = "R (Schulter rechts)",
      xboxLabel = "RB (Schulter rechts)",
      view = ControllerViewMode.TOP,
      bindable = true,
      safetyProtected = false,
      defaultSkill = "no",
      titleDe = "Verneinen / Nein (Fußball: Rechter Kick)",
      shortPressDe = "Spielt die Emotion „no“ (Kopfschütteln + Stimme). Im Fußballmodus tritt die Ente stattdessen mit dem rechten Fuß (kick_right).",
      longPressDe = "Keine gesonderte Langdruck-Funktion.",
      requiredPoseDe = "Stehend oder sitzend (im Fußballmodus stehend).",
      combosDe = "Konfigurierbar über pad.bind rb <skill>.",
    ),
    ControllerControlInfo(
      id = "lt",
      logicalKey = "lt",
      nintendoLabel = "ZL (Trigger links)",
      xboxLabel = "LT (Trigger links)",
      view = ControllerViewMode.TOP,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mouth_wheee",
      titleDe = "Schnabel öffnen + „Wheee“-Laut",
      shortPressDe = "Öffnet den Schnabel stufenlos proportional zum Druck – öffnet ihn auch zum Loslassen eines gegriffenen Objekts.",
      longPressDe = "Hält den Schnabel offen und spielt den „Wheee“-Entenlaut solange gedrückt.",
      requiredPoseDe = "Jede Position (auch sitzend).",
      combosDe = "Nicht umbelegbar (feste Hardware-Zuordnung in padd).",
    ),
    ControllerControlInfo(
      id = "rt",
      logicalKey = "rt",
      nintendoLabel = "ZR (Trigger rechts)",
      xboxLabel = "RT (Trigger rechts)",
      view = ControllerViewMode.TOP,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mouth_quack",
      titleDe = "Schnabel öffnen + Quaken",
      shortPressDe = "Öffnet den Schnabel stufenlos und quakt – öffnet den Schnabel auch zum Loslassen nach ground_pick.",
      longPressDe = "Hält den Schnabel weit geöffnet.",
      requiredPoseDe = "Jede Position (auch sitzend).",
      combosDe = "Nicht umbelegbar (feste Hardware-Zuordnung in padd).",
    ),
    ControllerControlInfo(
      id = "dpad_left",
      logicalKey = "dpad_left",
      nintendoLabel = "Steuerkreuz Links",
      xboxLabel = "D-Pad Links",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_move",
      titleDe = "Modus: Gehen (Move)",
      shortPressDe = "Wählt den Geh-Modus. Zentriert den Kopf wieder geradeaus.",
      longPressDe = "Wie kurzer Druck (direkte Moduswahl, kein Toggle).",
      requiredPoseDe = "Stehend (Policy aktiv).",
      combosDe = "Startmodus bei jedem Verbinden des Controllers.",
    ),
    ControllerControlInfo(
      id = "dpad_up",
      logicalKey = "dpad_up",
      nintendoLabel = "Steuerkreuz Oben",
      xboxLabel = "D-Pad Oben",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_head",
      titleDe = "Modus: Nur Kopf (Head)",
      shortPressDe = "Wählt die reine Kopf- & Halssteuerung. Körper bleibt stehen.",
      longPressDe = "Wie kurzer Druck.",
      requiredPoseDe = "Stehend oder sitzend.",
      combosDe = "Links = Kopf Yaw/Pitch, Rechts = Hals Pitch / Kopf Roll.",
    ),
    ControllerControlInfo(
      id = "dpad_right",
      logicalKey = "dpad_right",
      nintendoLabel = "Steuerkreuz Rechts",
      xboxLabel = "D-Pad Rechts",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_head_move",
      titleDe = "Modus: Gehen + Kopf (Head + Move)",
      shortPressDe = "Gleichzeitiges Gehen und Kopfsteuern. Mit Controller-IMU: erneut drücken zentriert den Gyro-Drift.",
      longPressDe = "Wie kurzer Druck.",
      requiredPoseDe = "Stehend (Policy aktiv).",
      combosDe = "Bei aktiviertem IMU-Kopfmodus zentriert jeder Druck die Blickmitte.",
    ),
    ControllerControlInfo(
      id = "dpad_down",
      logicalKey = "dpad_down",
      nintendoLabel = "Steuerkreuz Unten",
      xboxLabel = "D-Pad Unten",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_body_head",
      titleDe = "Modus: Körperhaltung + Kopf",
      shortPressDe = "Körper aufrichten, ducken, seitlich lehnen + Kopf steuern. Im Fußballmodus: autonomer Fußball!",
      longPressDe = "Wie kurzer Druck.",
      requiredPoseDe = "Stehend (Policy aktiv).",
      combosDe = "Beim Verlassen des Modus kehrt der Körper sanft in Normalhöhe zurück.",
    ),
    ControllerControlInfo(
      id = "left_stick",
      logicalKey = "left_stick",
      nintendoLabel = "Linker Joystick",
      xboxLabel = "Linker Joystick (LS)",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_dependent",
      titleDe = "Linker Joystick (modusabhängig)",
      shortPressDe = "Funktion hängt vom gewählten Steuerkreuz-Modus ab (Gehen / Kopf / Gehen+Drehen / Körperhaltung). Loslassen stoppt sofort (Deadman).",
      longPressDe = "Solange gehalten, wird der Befehl laufend gesendet.",
      requiredPoseDe = "Policy aktiv.",
      combosDe = "Siehe 4 Bewegungsmodi oben.",
    ),
    ControllerControlInfo(
      id = "right_stick",
      logicalKey = "right_stick",
      nintendoLabel = "Rechter Joystick",
      xboxLabel = "Rechter Joystick (RS)",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "mode_dependent",
      titleDe = "Rechter Joystick (modusabhängig)",
      shortPressDe = "Funktion hängt vom gewählten Steuerkreuz-Modus ab (Drehen / Hals+Roll / Kopf schauen).",
      longPressDe = "Solange gehalten, wird die Position/Drehung aktiv gehalten.",
      requiredPoseDe = "Policy aktiv.",
      combosDe = "Siehe 4 Bewegungsmodi oben.",
    ),
    ControllerControlInfo(
      id = "start",
      logicalKey = "start",
      nintendoLabel = "+ (Plus / Start)",
      xboxLabel = "Menu / Start",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "enable_home",
      titleDe = "Aufwecken / Policy An-Aus / Grundposition",
      shortPressDe = "1. Druck: Motoren an & 2 s Rampe in Grund-/Sitzposition. 2. Druck: Aufstehen & Lauf-Policy aktivieren. Danach schaltet jeder Druck die Policy an/aus.",
      longPressDe = "1,5 Sekunden halten: Fährt sofort in die Grundposition (Home-Pose), Motoren steif, Policy aus.",
      requiredPoseDe = "Jede sichere Stand- oder Sitzposition.",
      combosDe = "Sicherheitsfunktion – nicht umbelegbar.",
    ),
    ControllerControlInfo(
      id = "select",
      logicalKey = "select",
      nintendoLabel = "− (Minus / Select)",
      xboxLabel = "View / Select",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "rest_shutdown",
      titleDe = "Ruheposition (2 s) / Ausschalten (4 s)",
      shortPressDe = "Kurzer Druck löst absichtlich nichts aus (Schutz vor versehentlichem Berühren).",
      longPressDe = "2 Sekunden halten: Ente setzt sich ab, Motoren aus & Servos werden neu gestartet (robot.rest – löst auch Motor-Überlast!). 4 Sekunden halten: Ente fährt komplett herunter (robot.shutdown).",
      requiredPoseDe = "Jede Position.",
      combosDe = "Sicherheitsfunktion – nicht umbelegbar.",
    ),
    ControllerControlInfo(
      id = "home",
      logicalKey = "home",
      nintendoLabel = "Home (Haus)",
      xboxLabel = "Xbox / Guide",
      view = ControllerViewMode.FRONT,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "flashlight_toggle",
      titleDe = "Gesichtslicht umschalten / Controller wecken",
      shortPressDe = "Kurzes Antippen (< 1 s, beim Loslassen) schaltet das Gesichtslicht der Ente ein/aus (robot.flashlight toggle) und weckt einen gekoppelten Controller auf.",
      longPressDe = "Ab 1 s Halten keine Roboteraktion (schaltet Controller aus, ohne das Licht umzuschalten).",
      requiredPoseDe = "Jede Position.",
      combosDe = "Nicht umbelegbar. Zum erstmaligen Koppeln die kleine Sync-Taste an der Oberseite nutzen.",
    ),
    ControllerControlInfo(
      id = "sync",
      logicalKey = "sync",
      nintendoLabel = "Sync / Pairing (Oberseite)",
      xboxLabel = "Sync (Oberseite)",
      view = ControllerViewMode.TOP,
      bindable = false,
      safetyProtected = true,
      defaultSkill = "pad_pair",
      titleDe = "Bluetooth-Kopplungstaste",
      shortPressDe = "Kurzer Druck ohne Wirkung.",
      longPressDe = "An der Oberseite neben USB-C gedrückt halten, bis die Spieler-LEDs hin- und herlaufen (Pro Controller) bzw. schnell blinken (Xbox). Danach in der App „Controller koppeln“ starten.",
      requiredPoseDe = "Ente eingeschaltet.",
      combosDe = "Alternativ über NFC-Tag microduck_gamepad_pairing am Kopf der Ente.",
    ),
  )

  val guides: List<ControllerGuide> = listOf(
    ControllerGuide(
      id = "power_on",
      titleDe = "Ente einschalten",
      stepsDe = listOf(
        "Stelle die Microduck auf eine ebene Fläche mit etwas Platz.",
        "Schalte den Hauptschalter ein und warte ca. 20–30 Sekunden, bis das Boot-Quaken ertönt.",
        "Verbinde dich in der App (WLAN-Suche oder gespeicherte Ente).",
      ),
    ),
    ControllerGuide(
      id = "pair_controller",
      titleDe = "Controller verbinden",
      stepsDe = listOf(
        "Bereits gekoppelt: Kurz die Home-Taste drücken – die Ente begrüßt den Controller mit einem Quaken.",
        "Neu koppeln: Kleine Sync-Taste an der Oberseite (neben USB-C) halten, bis die LEDs laufen/schnell blinken.",
        "In der App unter Einstellungen → Controller auf „Controller koppeln“ tippen (oder NFC-Tag an den Kopf halten).",
      ),
    ),
    ControllerGuide(
      id = "stand_up",
      titleDe = "Aufstehen",
      stepsDe = listOf(
        "Auf dem Controller: Taste + (Start) einmal kurz drücken (Motoren an), dann ein zweites Mal drücken – die Ente steht auf und ist gehbereit.",
        "Sitzt sie bereits bei aktiver Policy: Untere Taste (Nintendo B / Xbox A) kurz drücken.",
        "In der App: Modus „LAUFEN“ wählen oder im Tab Steuern „Aufstehen“ antippen.",
      ),
    ),
    ControllerGuide(
      id = "sit_down",
      titleDe = "Hinsetzen",
      stepsDe = listOf(
        "Controller: Untere Taste (Nintendo B / Xbox A) kurz drücken – die Ente setzt sich kontrolliert ab.",
        "App: Im Tab Steuern auf den roten „SITZ“-Button tippen oder „Setz dich hin“ sagen.",
        "Hinweis: Im Sitzen sind nur Aufstehen und spezielle Sitz-Skills (entry_pose=seated) erlaubt.",
      ),
    ),
    ControllerGuide(
      id = "walk_and_look",
      titleDe = "Gehen und gleichzeitig schauen",
      stepsDe = listOf(
        "Steuerkreuz RECHTS drücken (Modus „Gehen + Kopf“).",
        "Mit dem linken Joystick vor-/rückwärts gehen und drehen.",
        "Mit dem rechten Joystick den Kopf schwenken – oder bei aktiviertem Controller-IMU einfach den ganzen Controller neigen (nochmal Steuerkreuz RECHTS zentriert die Mitte).",
      ),
    ),
    ControllerGuide(
      id = "move_head",
      titleDe = "Kopf bewegen (ohne zu laufen)",
      stepsDe = listOf(
        "Steuerkreuz OBEN drücken (Modus „Nur Kopf“).",
        "Linker Stick dreht den Kopf (Links/Rechts) und nickt (Hoch/Runter).",
        "Rechter Stick neigt den Hals vor/zurück und legt den Kopf neugierig schief (Roll).",
      ),
    ),
    ControllerGuide(
      id = "open_beak",
      titleDe = "Schnabel öffnen",
      stepsDe = listOf(
        "Linken Trigger ZL (LT) drücken: Schnabel öffnet sich stufenlos + „Wheee“-Laut solange gehalten.",
        "Rechten Trigger ZR (RT) drücken: Schnabel öffnet sich + Quaken.",
        "Beim Loslassen schließt sich der Schnabel automatisch wieder.",
      ),
    ),
    ControllerGuide(
      id = "pick_up_object",
      titleDe = "Einen Gegenstand aufheben (Greifen)",
      stepsDe = listOf(
        "Lege einen kleinen, leichten Gegenstand ca. 8–12 cm direkt vor die Ente (stehend, Policy aktiv).",
        "Drücke die rechte Taste (Nintendo A / Xbox B) für ground_pick – oder nutze in der App „Greifen“ (bzw. bei installiertem object-grasp-v2 mit Ziel-Koordinate x/y).",
        "Wichtig: Die Ente greift mit dem Schnabel und richtet sich geschlossen wieder auf. Der Schnabel muss beim Aufheben NICHT manuell geöffnet werden.",
      ),
    ),
    ControllerGuide(
      id = "release_object",
      titleDe = "Einen Gegenstand loslassen",
      stepsDe = listOf(
        "Nach ground_pick hält die Ente den Gegenstand im geschlossenen Schnabel.",
        "Tippe kurz auf ZL (LT) oder ZR (RT) (oder in der App „Schnabel öffnen“), um den Schnabel zu öffnen und das Objekt fallen zu lassen.",
      ),
    ),
    ControllerGuide(
      id = "home_pose",
      titleDe = "Zur Grundposition zurückkehren",
      stepsDe = listOf(
        "Halte + (Start) 1,5 Sekunden lang gedrückt.",
        "Die Ente kehrt sofort in die neutrale Grundhaltung (Home-Pose) zurück; die Lauf-Policy pausiert, Motoren bleiben stabil.",
      ),
    ),
    ControllerGuide(
      id = "disable_motors",
      titleDe = "Motoren deaktivieren & Servos zurücksetzen",
      stepsDe = listOf(
        "Halte − (Select) genau 2 Sekunden lang gedrückt, bis die Ente sich hinsetzt.",
        "Sie geht sanft in die Ruheposition, schaltet die Motorkraft ab und startet die Servos neu (hilft auch nach einer Motor-Überlast!).",
        "In der App: Der rote STOPP-Button stoppt sofort jede Bewegung; unter Diagnose steht zusätzlich „Ruhe / Motoren aus“ (robot.rest).",
      ),
    ),
    ControllerGuide(
      id = "power_off",
      titleDe = "Ente sicher ausschalten",
      stepsDe = listOf(
        "Halte − (Select) 4 Sekunden lang gedrückt.",
        "Nach 2 Sekunden setzt sich die Ente ab (Ruhe), und sobald sie sicher ruht, schaltet sich der Rechner automatisch aus.",
        "Danach den physischen Akkuschalter ausschalten.",
      ),
    ),
    ControllerGuide(
      id = "reconnect_controller",
      titleDe = "Controller neu verbinden",
      stepsDe = listOf(
        "Bricht die Verbindung während des Laufens für > 1 s ab, fragt die Ente mit einem steigenden Quaken und setzt sich sicher hin.",
        "Drücke kurz die Home-Taste am Controller – nach dem Begrüßungs-Quaken drücke Nintendo B / Xbox A zum Aufstehen.",
      ),
    ),
    ControllerGuide(
      id = "troubleshooting",
      titleDe = "Häufige Probleme schnell lösen",
      stepsDe = listOf(
        "„Die Ente bewegt nur den Kopf und läuft nicht!“ → Du bist im Kopf-Modus (Steuerkreuz Oben) oder Haltungs-Modus (Unten). Drücke Steuerkreuz LINKS für normales Gehen.",
        "„Sticks bewegen sich, Ente steht still“ → Policy pausiert oder Ente sitzt. Drücke + (Start) kurz zum Aktivieren.",
        "„Taste A und B verwechselt“ → Der Pro Controller druckt Nintendo-Buchstaben (B unten = Aufstehen/Sitzen, A rechts = Greifen).",
        "„Ein Motor hat abgeschaltet (Überlast)“ → − (Select) 2 Sekunden halten für robot.rest, dann neu mit + (Start) aufstehen.",
      ),
    ),
  )

  val bindableLogicalKeys: Set<String> = setOf("a", "b", "x", "y", "lb", "rb")

  val defaultBindings: Map<String, String> = controls
    .filter { it.bindable }
    .associate { it.logicalKey to it.defaultSkill }

  fun controlByLogicalKey(logicalKey: String): ControllerControlInfo? =
    controls.firstOrNull { it.logicalKey.equals(logicalKey.trim(), ignoreCase = true) }

  fun controlById(id: String): ControllerControlInfo? =
    controls.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

  fun controlsForView(view: ControllerViewMode): List<ControllerControlInfo> =
    if (view == ControllerViewMode.DETAIL) controls else controls.filter { it.view == view }

  fun labelForLogicalKey(logicalKey: String, layout: ControllerLayoutMode): String =
    controlByLogicalKey(logicalKey)?.labelFor(layout) ?: logicalKey

  fun searchGuides(query: String): List<ControllerGuide> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return guides
    return guides.filter { g ->
      g.titleDe.lowercase().contains(q) || g.stepsDe.any { it.lowercase().contains(q) }
    }
  }
}

// =================================================================================================
// 2. Skill Hub Models, Manifest Schema v2 Parser, and Security Validator
// =================================================================================================

enum class SkillOrigin(val labelDe: String) {
  OFFICIAL("Offiziell (Pollen Robotics)"),
  COMMUNITY("Community (Hugging Face)"),
  CUSTOM_IMPORT("Eigener ONNX-Import"),
  LOCAL_SEQUENCE("Eigener Ablauf"),
  BUILT_IN("Vorinstalliert"),
}

enum class SkillCompatStatus(val labelDe: String) {
  COMPATIBLE("Kompatibel"),
  NEEDS_FIRMWARE_UPDATE("Firmware-Update erforderlich"),
  NEEDS_COMMUNITY_OPT_IN("Community-Freigabe erforderlich"),
  INCOMPATIBLE("Nicht kompatibel"),
  UNVERIFIED_NO_MANIFEST("Ungeprüft (kein manifest.json)"),
}

enum class HardwareVerification(val labelDe: String) {
  TESTED_ON_HARDWARE("Auf Hardware getestet"),
  SIMULATION_ONLY("Nur Simulation"),
  UNKNOWN("Nicht angegeben"),
}

data class PolicyManifest(
  val schemaVersion: Int,
  val name: String,
  val robotModel: String,
  val modelApi: Int,
  val layout: String?,
  val obsDim: Int,
  val actionDim: Int,
  val isRecurrent: Boolean,
  val entryPose: String,
  val kind: String,
  val mouth: String?,
  val commandEncoding: String,
  val commandDefault: List<Double>,
  val commandMin: List<Double>?,
  val commandMax: List<Double>?,
  val unwindCommand: List<Double>?,
  val holdSecondsDefault: Double?,
  val onnxFile: String,
  val onnxSha256: String?,
  val previewPath: String?,
  val testedOnHardware: Boolean?,
  val fromFallback: Boolean = false,
)

data class SkillCatalogItem(
  val repoId: String,
  val name: String,
  val author: String,
  val descriptionDe: String,
  val category: String,
  val sha: String?,
  val downloads: Int?,
  val likes: Int?,
  val lastModified: String?,
  val license: String?,
  val previewUrl: String?,
  val onnxFilename: String?,
  val onnxSizeBytes: Long?,
  val onnxSha256: String?,
  val manifest: PolicyManifest?,
  val origin: SkillOrigin,
  val compatStatus: SkillCompatStatus,
  val compatReasonDe: String,
  val hwVerification: HardwareVerification,
  val hasForbiddenFiles: Boolean,
  val forbiddenFiles: List<String> = emptyList(),
  val installed: Boolean = false,
  val favorite: Boolean = false,
) {
  fun downloadsLabel(): String = downloads?.toString() ?: "Nicht angegeben"
  fun likesLabel(): String = likes?.toString() ?: "Nicht angegeben"
  fun licenseLabel(): String = license?.takeIf { it.isNotBlank() } ?: "Nicht angegeben"
}

object PolicyManifestParser {
  private val VIDEO_EXTS = listOf(".mp4", ".webm", ".mov")

  /**
   * Resolves preview media path according to official priority:
   * `media/preview.mp4` -> `preview.mp4` -> nested `preview*.{mp4,webm,mov}` -> any `{mp4,webm,mov}` -> any `.gif`.
   */
  fun resolvePreviewPath(repoFiles: List<String>, explicitPath: String? = null): String? {
    val safeFiles = repoFiles.filter { SkillSecurityValidator.isSafeRepoRelativePath(it) }
    if (!explicitPath.isNullOrBlank() && SkillSecurityValidator.isSafeRepoRelativePath(explicitPath)) {
      if (safeFiles.isEmpty() || safeFiles.any { it.equals(explicitPath, ignoreCase = true) }) {
        return explicitPath
      }
    }
    safeFiles.firstOrNull { it.equals("media/preview.mp4", ignoreCase = true) }?.let { return it }
    safeFiles.firstOrNull { it.equals("preview.mp4", ignoreCase = true) }?.let { return it }
    safeFiles.firstOrNull { f ->
      val lower = f.lowercase()
      val base = lower.substringAfterLast('/')
      base.startsWith("preview") && VIDEO_EXTS.any { base.endsWith(it) }
    }?.let { return it }
    safeFiles.firstOrNull { f ->
      val lower = f.lowercase()
      VIDEO_EXTS.any { lower.endsWith(it) }
    }?.let { return it }
    safeFiles.firstOrNull { it.lowercase().endsWith(".gif") }?.let { return it }
    return null
  }

  /** Parses official `manifest.json` (schema v1/v2). */
  fun parseManifestJson(
    jsonStr: String,
    repoFiles: List<String> = emptyList(),
  ): PolicyManifest? {
    return try {
      val root = JSONObject(jsonStr)
      val robotObj = root.optJSONObject("robot")
      val robotModel = robotObj?.optString("model")
        ?.takeIf { it.isNotBlank() }
        ?: root.optString("robot_model", "microduck").ifBlank { "microduck" }
      val modelApi = when {
        robotObj != null && robotObj.has("model_api") -> robotObj.optInt("model_api", 1)
        root.has("model_api") -> root.optInt("model_api", 1)
        else -> 1
      }
      val layout = robotObj?.optString("layout")?.takeIf { it.isNotBlank() }
        ?: root.optString("layout").takeIf { it.isNotBlank() }

      val ioObj = root.optJSONObject("io") ?: root.optJSONObject("policy")
      val obsDim = ioObj?.optInt("obs_dim", 0)?.takeIf { it > 0 }
        ?: root.optInt("obs_dim", if (modelApi >= 3) 65 else 61)
      val actionDim = ioObj?.optInt("action_dim", 0)?.takeIf { it > 0 }
        ?: root.optInt("action_dim", if (modelApi >= 3) 15 else 14)
      val isRecurrent = ioObj?.optBoolean("recurrent", false)
        ?: root.optBoolean("recurrent", modelApi == 2)

      val entryPose = root.optString("entry_pose", "standing").ifBlank { "standing" }.lowercase()
      val kind = root.optString("kind", "episodic").ifBlank { "episodic" }.lowercase()
      val mouth = root.optString("mouth").takeIf { it.isNotBlank() }?.lowercase()
        ?: ioObj?.optString("mouth")?.takeIf { it.isNotBlank() }?.lowercase()

      val cmdObj = root.optJSONObject("command")
      val commandEncoding = cmdObj?.optString("encoding", "constant")?.ifBlank { "constant" }?.lowercase()
        ?: root.optString("command_encoding", "constant").ifBlank { "constant" }.lowercase()
      val cmdDefault = parseDoubleList(cmdObj?.optJSONArray("default") ?: root.optJSONArray("command_default"))
      val cmdMin = parseDoubleListOrNull(cmdObj?.optJSONArray("min") ?: root.optJSONArray("command_min"))
      val cmdMax = parseDoubleListOrNull(cmdObj?.optJSONArray("max") ?: root.optJSONArray("command_max"))
      val unwind = parseDoubleListOrNull(cmdObj?.optJSONArray("unwind") ?: root.optJSONArray("unwind_command"))
      val holdDefault = when {
        cmdObj != null && cmdObj.has("hold_s") -> cmdObj.optDouble("hold_s").takeIf { it.isFinite() }
        root.has("hold_s") -> root.optDouble("hold_s").takeIf { it.isFinite() }
        kind == "perpetual" -> 3.0
        else -> null
      }

      val onnxFile = root.optString("onnx").takeIf { it.isNotBlank() }
        ?: root.optString("policy_file").takeIf { it.isNotBlank() }
        ?: repoFiles.firstOrNull { it.lowercase().endsWith(".onnx") }
        ?: "policy.onnx"

      val onnxSha = root.optString("onnx_sha256").takeIf { it.isNotBlank() }
        ?: root.optString("sha256").takeIf { it.isNotBlank() }

      val explicitPreview = root.optString("preview").takeIf { it.isNotBlank() }
        ?: root.optJSONObject("media")?.optString("preview")?.takeIf { it.isNotBlank() }
      val resolvedPreview = resolvePreviewPath(repoFiles, explicitPreview)

      val hwObj = root.optJSONObject("verification") ?: root.optJSONObject("hardware")
      val testedOnHw: Boolean? = when {
        root.has("tested_on_hardware") && !root.isNull("tested_on_hardware") -> root.optBoolean("tested_on_hardware")
        hwObj != null && hwObj.has("tested_on_hardware") -> hwObj.optBoolean("tested_on_hardware")
        else -> null
      }

      PolicyManifest(
        schemaVersion = root.optInt("schema_version", 2),
        name = root.optString("name").ifBlank { onnxFile.substringBeforeLast('.') },
        robotModel = robotModel,
        modelApi = modelApi,
        layout = layout,
        obsDim = obsDim,
        actionDim = actionDim,
        isRecurrent = isRecurrent,
        entryPose = entryPose,
        kind = kind,
        mouth = mouth,
        commandEncoding = commandEncoding,
        commandDefault = cmdDefault,
        commandMin = cmdMin,
        commandMax = cmdMax,
        unwindCommand = unwind,
        holdSecondsDefault = holdDefault,
        onnxFile = onnxFile,
        onnxSha256 = onnxSha,
        previewPath = resolvedPreview,
        testedOnHardware = testedOnHw,
        fromFallback = false,
      )
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Fallback parser for repositories without `manifest.json` (e.g., `fffiloni/microduck-polite-bow-b1d864`
   * using `preview_metrics.json` / `motion_spec.json`). Always flags `fromFallback = true` so the
   * security validator surfaces [SkillCompatStatus.UNVERIFIED_NO_MANIFEST].
   */
  fun parseFallbackFromRepoMetadata(
    repoId: String,
    previewMetricsJson: String? = null,
    motionSpecJson: String? = null,
    repoFiles: List<String> = emptyList(),
  ): PolicyManifest? {
    val metrics = previewMetricsJson?.let { runCatching { JSONObject(it) }.getOrNull() }
    val motion = motionSpecJson?.let { runCatching { JSONObject(it) }.getOrNull() }
    val onnxFile = repoFiles.firstOrNull { it.lowercase().endsWith(".onnx") }
    if (metrics == null && motion == null && onnxFile == null) return null

    val obsDim = metrics?.optInt("obs_dim", 0)?.takeIf { it > 0 }
      ?: motion?.optInt("obs_dim", 0)?.takeIf { it > 0 }
      ?: 61
    val actionDim = metrics?.optInt("action_dim", 0)?.takeIf { it > 0 }
      ?: motion?.optInt("action_dim", 0)?.takeIf { it > 0 }
      ?: 14
    val entryPose = motion?.optString("entry_pose")?.takeIf { it.isNotBlank() }?.lowercase()
      ?: metrics?.optString("entry_pose")?.takeIf { it.isNotBlank() }?.lowercase()
      ?: "standing"
    val kind = motion?.optString("kind")?.takeIf { it.isNotBlank() }?.lowercase()
      ?: "episodic"
    val modelApi = if (obsDim == 65 && actionDim == 15) 3 else 1

    return PolicyManifest(
      schemaVersion = 0,
      name = repoId.substringAfter('/'),
      robotModel = "microduck",
      modelApi = modelApi,
      layout = if (modelApi >= 3) "mouth-v1" else null,
      obsDim = obsDim,
      actionDim = actionDim,
      isRecurrent = false,
      entryPose = entryPose,
      kind = kind,
      mouth = if (actionDim == 15) "policy" else null,
      commandEncoding = "constant",
      commandDefault = emptyList(),
      commandMin = null,
      commandMax = null,
      unwindCommand = null,
      holdSecondsDefault = null,
      onnxFile = onnxFile ?: "policy.onnx",
      onnxSha256 = null,
      previewPath = resolvePreviewPath(repoFiles),
      testedOnHardware = null,
      fromFallback = true,
    )
  }

  private fun parseDoubleList(arr: JSONArray?): List<Double> {
    if (arr == null) return emptyList()
    return buildList(arr.length()) {
      for (i in 0 until arr.length()) {
        val v = arr.optDouble(i)
        if (v.isFinite()) add(v)
      }
    }
  }

  private fun parseDoubleListOrNull(arr: JSONArray?): List<Double>? {
    if (arr == null || arr.length() == 0) return null
    val list = parseDoubleList(arr)
    return list.takeIf { it.size == arr.length() }
  }
}

data class ValidationResult(
  val ok: Boolean,
  val errors: List<String> = emptyList(),
  val warnings: List<String> = emptyList(),
  val compatStatus: SkillCompatStatus? = null,
) {
  val primaryMessageDe: String
    get() = errors.firstOrNull() ?: warnings.firstOrNull() ?: "OK"
}

data class OnnxInspectionReport(
  val ok: Boolean,
  val obsDim: Int? = null,
  val actionDim: Int? = null,
  val isRecurrent: Boolean = false,
  val inferredModelApi: Int? = null,
  val smokeMaxDiff: Double? = null,
  val errorDe: String? = null,
)

interface OnnxPolicyInspector {
  fun inspect(bytes: ByteArray, expectedModelApi: Int?): OnnxInspectionReport
}

/**
 * Production ONNX Runtime inspector using [OrtEnvironment] & [OrtSession]:
 * verifies `float32` I/O types, supported `(61,14)` / `(65,15)` policy tensor families,
 * optional LSTM `h_in`/`c_in` states, and performs a 3-pass smoke run (1× zero + 2× noise ±0.05)
 * verifying finiteness and `maxDiff >= 1e-9`.
 */
object OrtOnnxPolicyInspector : OnnxPolicyInspector {
  override fun inspect(bytes: ByteArray, expectedModelApi: Int?): OnnxInspectionReport {
    return try {
      val env = OrtEnvironment.getEnvironment()
      OrtSession.SessionOptions().use { opts ->
        opts.setIntraOpNumThreads(2)
        env.createSession(bytes, opts).use { session ->
          inspectSession(env, session, expectedModelApi)
        }
      }
    } catch (e: UnsatisfiedLinkError) {
      OnnxInspectionReport(
        ok = false,
        errorDe = "ONNX-Runtime-Bibliothek auf diesem Host nicht verfügbar: ${e.message}",
      )
    } catch (e: Throwable) {
      OnnxInspectionReport(
        ok = false,
        errorDe = "ONNX-Modell konnte nicht geladen oder geprüft werden: ${e.message}",
      )
    }
  }

  private fun inspectSession(
    env: OrtEnvironment,
    session: OrtSession,
    expectedModelApi: Int?,
  ): OnnxInspectionReport {
    val inputInfo = session.inputInfo
    val outputInfo = session.outputInfo
    if (inputInfo.isEmpty() || outputInfo.isEmpty()) {
      return OnnxInspectionReport(false, errorDe = "ONNX-Modell hat keine gültigen Eingänge oder Ausgänge.")
    }

    var obsName: String? = null
    var obsDim: Int? = null
    val stateShapes = linkedMapOf<String, LongArray>()

    for ((name, nodeInfo) in inputInfo) {
      val tInfo = nodeInfo.info as? TensorInfo
        ?: return OnnxInspectionReport(false, errorDe = "Eingang „$name“ ist kein Tensor.")
      if (tInfo.type != OnnxJavaType.FLOAT) {
        return OnnxInspectionReport(false, errorDe = "Eingang „$name“ muss float32 sein (gefunden: ${tInfo.type}).")
      }
      val shape = tInfo.shape.map { if (it <= 0L) 1L else it }.toLongArray()
      val lower = name.lowercase()
      if (lower == "h_in" || lower == "c_in" || lower.contains("hidden") || lower.contains("cell")) {
        var elems = 1L
        for (d in shape) {
          elems *= d
          if (elems > SkillSecurityValidator.MAX_LSTM_STATE_ELEMENTS) {
            return OnnxInspectionReport(false, errorDe = "LSTM-Zustand „$name“ überschreitet das Speicherlimit.")
          }
        }
        stateShapes[name] = shape
      } else if (obsName == null || lower == "obs" || lower == "observation") {
        if (shape.size != 2 || shape[0] != 1L) {
          return OnnxInspectionReport(
            false,
            errorDe = "Beobachtungseingang „$name“ hat ungültige Form ${shape.contentToString()} (erwartet [1, 61] oder [1, 65]).",
          )
        }
        obsName = name
        obsDim = shape[1].toInt()
      }
    }

    var actionDim: Int? = null
    for ((name, nodeInfo) in outputInfo) {
      val tInfo = nodeInfo.info as? TensorInfo
        ?: return OnnxInspectionReport(false, errorDe = "Ausgang „$name“ ist kein Tensor.")
      if (tInfo.type != OnnxJavaType.FLOAT) {
        return OnnxInspectionReport(false, errorDe = "Ausgang „$name“ muss float32 sein (gefunden: ${tInfo.type}).")
      }
      val shape = tInfo.shape.map { if (it <= 0L) 1L else it }.toLongArray()
      val lower = name.lowercase()
      if (actionDim == null && lower != "h_out" && lower != "c_out" && !lower.contains("hidden") && !lower.contains("cell")) {
        if (shape.size != 2 || shape[0] != 1L) {
          return OnnxInspectionReport(
            false,
            errorDe = "Aktionsausgang „$name“ hat ungültige Form ${shape.contentToString()} (erwartet [1, 14] oder [1, 15]).",
          )
        }
        actionDim = shape[1].toInt()
      }
    }

    val oDim = obsDim ?: return OnnxInspectionReport(false, errorDe = "Kein Beobachtungseingang im ONNX-Modell gefunden.")
    val aDim = actionDim ?: return OnnxInspectionReport(false, errorDe = "Kein Aktionsausgang im ONNX-Modell gefunden.")
    val validFamily = (oDim == 61 && aDim == 14) || (oDim == 65 && aDim == 15)
    if (!validFamily) {
      return OnnxInspectionReport(
        false,
        obsDim = oDim,
        actionDim = aDim,
        errorDe = "Nicht unterstützte Policy-Dimensionen ($oDim → $aDim). Erlaubt sind nur (61 → 14) oder (65 → 15).",
      )
    }

    val isRecurrent = stateShapes.isNotEmpty()
    val inferredApi = when {
      oDim == 65 && aDim == 15 -> 3
      isRecurrent -> 2
      else -> 1
    }
    if (expectedModelApi != null && inferredApi > expectedModelApi) {
      return OnnxInspectionReport(
        false,
        obsDim = oDim,
        actionDim = aDim,
        isRecurrent = isRecurrent,
        inferredModelApi = inferredApi,
        errorDe = "ONNX-Modell benötigt Model-API $inferredApi, Ente unterstützt aber nur API $expectedModelApi.",
      )
    }

    // Smoke-Run: 1x Zero + 2x Noise (±0.05) checking finiteness and non-constant output
    val rng = Random(42)
    val zeroInput = FloatArray(oDim)
    val noise1 = FloatArray(oDim) { (rng.nextFloat() * 0.10f) - 0.05f }
    val noise2 = FloatArray(oDim) { (rng.nextFloat() * 0.10f) - 0.05f }

    val out0 = runSingleInference(env, session, obsName!!, zeroInput, stateShapes)
      ?: return OnnxInspectionReport(false, oDim, aDim, isRecurrent, inferredApi, errorDe = "Smoke-Test (Null-Eingabe) lieferte ungültige Werte.")
    val out1 = runSingleInference(env, session, obsName, noise1, stateShapes)
      ?: return OnnxInspectionReport(false, oDim, aDim, isRecurrent, inferredApi, errorDe = "Smoke-Test (Rauschen 1) lieferte ungültige Werte.")
    val out2 = runSingleInference(env, session, obsName, noise2, stateShapes)
      ?: return OnnxInspectionReport(false, oDim, aDim, isRecurrent, inferredApi, errorDe = "Smoke-Test (Rauschen 2) lieferte ungültige Werte.")

    var maxDiff = 0.0
    for (i in out0.indices) {
      if (!out0[i].isFinite() || !out1[i].isFinite() || !out2[i].isFinite()) {
        return OnnxInspectionReport(false, oDim, aDim, isRecurrent, inferredApi, errorDe = "ONNX-Ausgabe enthält NaN oder Infinity.")
      }
      maxDiff = max(maxDiff, abs(out1[i] - out0[i]).toDouble())
      maxDiff = max(maxDiff, abs(out2[i] - out0[i]).toDouble())
      maxDiff = max(maxDiff, abs(out2[i] - out1[i]).toDouble())
    }
    if (maxDiff < SkillSecurityValidator.SMOKE_RUN_MIN_DIFF) {
      return OnnxInspectionReport(
        false,
        obsDim = oDim,
        actionDim = aDim,
        isRecurrent = isRecurrent,
        inferredModelApi = inferredApi,
        smokeMaxDiff = maxDiff,
        errorDe = "ONNX-Smoke-Test fehlgeschlagen: Modell reagiert nicht auf Eingaben (maxDiff=$maxDiff).",
      )
    }

    return OnnxInspectionReport(
      ok = true,
      obsDim = oDim,
      actionDim = aDim,
      isRecurrent = isRecurrent,
      inferredModelApi = inferredApi,
      smokeMaxDiff = maxDiff,
    )
  }

  private fun runSingleInference(
    env: OrtEnvironment,
    session: OrtSession,
    obsName: String,
    obsValues: FloatArray,
    stateShapes: Map<String, LongArray>,
  ): FloatArray? {
    val tensors = mutableListOf<OnnxTensor>()
    return try {
      val feed = linkedMapOf<String, OnnxTensor>()
      val obsTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(obsValues), longArrayOf(1L, obsValues.size.toLong()))
      tensors.add(obsTensor)
      feed[obsName] = obsTensor
      for ((name, shape) in stateShapes) {
        val count = shape.fold(1L) { acc, d -> acc * d }.toInt()
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(count)), shape)
        tensors.add(t)
        feed[name] = t
      }
      session.run(feed).use { res ->
        val raw = res[0].value
        when (raw) {
          is Array<*> -> (raw.firstOrNull() as? FloatArray)?.copyOf()
          is FloatArray -> raw.copyOf()
          else -> null
        }
      }
    } catch (_: Throwable) {
      null
    } finally {
      for (t in tensors) {
        try { t.close() } catch (_: Exception) {}
      }
    }
  }
}

/**
 * Security, schema, ONNX, command-range, and execution-precondition gate for all Microduck skills.
 */
object SkillSecurityValidator {
  const val MAX_ONNX_BYTES: Long = 26_214_400L // 25 MiB
  const val MAX_METADATA_BYTES: Long = 1_048_576L // 1 MiB
  const val SMOKE_RUN_MIN_DIFF: Double = 1e-9
  const val MAX_LSTM_STATE_ELEMENTS: Long = 1_048_576L
  const val MAX_HOLD_SECONDS: Double = 30.0

  val ALLOWED_EXTENSIONS: Set<String> = setOf(
    ".onnx", ".json", ".md", ".txt", ".mp4", ".webm", ".mov", ".gif", ".png", ".jpg", ".jpeg", ".webp"
  )
  val FORBIDDEN_EXTENSIONS: Set<String> = setOf(
    ".pt", ".pth", ".pkl", ".ckpt", ".py", ".sh", ".bat", ".cmd", ".ps1", ".so", ".dll", ".exe", ".dylib"
  )
  val VALID_ENTRY_POSES: Set<String> = setOf("standing", "seated")
  val VALID_KINDS: Set<String> = setOf("episodic", "perpetual", "scripted")
  val VALID_COMMAND_ENCODINGS: Set<String> = setOf("constant")

  private val REPO_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}/[A-Za-z0-9._-]{1,96}$")
  private val SAFE_SINGLE_FILENAME_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

  fun isValidRepoId(repoId: String): Boolean {
    val trimmed = repoId.trim()
    if (!REPO_ID_REGEX.matches(trimmed)) return false
    if (trimmed.contains("..") || trimmed.startsWith(".") || trimmed.endsWith(".")) return false
    return true
  }

  /** Validates a single-segment filename (forbids `/`, `\`, `..`, null bytes). */
  fun isSafeFilename(filename: String): Boolean {
    if (filename.isEmpty() || filename.contains("..") || filename.contains('/') || filename.contains('\\')) {
      return false
    }
    return SAFE_SINGLE_FILENAME_REGEX.matches(filename)
  }

  /** Validates a relative path inside a Hugging Face repository (forbids `..`, absolute paths, drive letters). */
  fun isSafeRepoRelativePath(path: String): Boolean {
    if (path.isBlank()) return false
    if (path.startsWith("/") || path.startsWith("\\") || path.contains('\\') || path.contains('\u0000')) {
      return false
    }
    if (path.length >= 2 && path[1] == ':') return false
    val segments = path.split('/')
    return segments.all { seg ->
      seg.isNotEmpty() && seg != "." && seg != ".." && !seg.contains("..")
    }
  }

  fun extensionOf(path: String): String {
    val base = path.substringAfterLast('/')
    val dot = base.lastIndexOf('.')
    return if (dot >= 0) base.substring(dot).lowercase() else ""
  }

  fun isForbiddenFile(path: String): Boolean = extensionOf(path) in FORBIDDEN_EXTENSIONS

  fun isAllowedFile(path: String): Boolean {
    if (!isSafeRepoRelativePath(path)) return false
    val ext = extensionOf(path)
    return ext in ALLOWED_EXTENSIONS && ext !in FORBIDDEN_EXTENSIONS
  }

  /** Splits repo files into `(allowedFiles, forbiddenFiles)`. */
  fun classifyRepoFiles(files: List<String>): Pair<List<String>, List<String>> {
    val allowed = mutableListOf<String>()
    val forbidden = mutableListOf<String>()
    for (f in files) {
      if (!isSafeRepoRelativePath(f) || isForbiddenFile(f)) {
        forbidden.add(f)
      } else if (isAllowedFile(f)) {
        allowed.add(f)
      }
    }
    return allowed to forbidden
  }

  fun validateFileSize(sizeBytes: Long, isOnnx: Boolean): ValidationResult {
    if (sizeBytes <= 0L) {
      return ValidationResult(false, listOf("Datei ist leer (0 Bytes)."))
    }
    val limit = if (isOnnx) MAX_ONNX_BYTES else MAX_METADATA_BYTES
    if (sizeBytes > limit) {
      val limitMb = limit / (1024 * 1024)
      return ValidationResult(
        false,
        listOf("Datei überschreitet das Sicherheitslimit von $limitMb MiB ($sizeBytes Bytes)."),
      )
    }
    return ValidationResult(true)
  }

  fun computeSha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  fun verifySha256(bytes: ByteArray, expectedHex: String?): ValidationResult {
    if (expectedHex.isNullOrBlank()) return ValidationResult(true)
    val actual = computeSha256Hex(bytes)
    return if (actual.equals(expectedHex.trim(), ignoreCase = true)) {
      ValidationResult(true)
    } else {
      ValidationResult(
        false,
        listOf("SHA-256-Prüfsumme stimmt nicht überein (erwartet ${expectedHex.take(12)}…, erhalten ${actual.take(12)}…)."),
      )
    }
  }

  fun validateManifestCompatibility(
    manifest: PolicyManifest?,
    origin: SkillOrigin,
    robotModelApi: Int,
    communityAllowed: Boolean,
    repoFiles: List<String> = emptyList(),
  ): Pair<SkillCompatStatus, String> {
    if (manifest == null) {
      return SkillCompatStatus.UNVERIFIED_NO_MANIFEST to
        "Kein manifest.json im Repository – Skill ist ungeprüft und kann nicht automatisch verifiziert werden."
    }

    if (!manifest.robotModel.equals("microduck", ignoreCase = true)) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Falscher Robotertyp „${manifest.robotModel}“ (nur „microduck“ unterstützt)."
    }

    val validDims = (manifest.obsDim == 61 && manifest.actionDim == 14) ||
      (manifest.obsDim == 65 && manifest.actionDim == 15)
    if (!validDims) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Ungültige Tensor-Dimensionen (${manifest.obsDim} → ${manifest.actionDim}). Erlaubt: (61→14) oder (65→15)."
    }

    if (manifest.mouth == "policy" && manifest.actionDim != 15) {
      return SkillCompatStatus.INCOMPATIBLE to
        "mouth=policy erfordert zwingend 15 Aktionen (65→15, mouth-v1), nicht ${manifest.actionDim}."
    }

    if (manifest.entryPose !in VALID_ENTRY_POSES) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Ungültige Startpose „${manifest.entryPose}“ (erlaubt: standing, seated)."
    }

    if (manifest.kind !in VALID_KINDS) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Ungültiger Skill-Typ „${manifest.kind}“."
    }

    if (manifest.commandEncoding !in VALID_COMMAND_ENCODINGS) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Befehls-Kodierung „${manifest.commandEncoding}“ wird für generische Skills nicht unterstützt (nur constant)."
    }

    if (!isSafeRepoRelativePath(manifest.onnxFile) || !manifest.onnxFile.lowercase().endsWith(".onnx")) {
      return SkillCompatStatus.INCOMPATIBLE to
        "Unsicherer oder ungültiger ONNX-Dateipfad „${manifest.onnxFile}“."
    }

    if (manifest.fromFallback) {
      if (manifest.modelApi > robotModelApi) {
        return SkillCompatStatus.NEEDS_FIRMWARE_UPDATE to
          "Benötigt Firmware Model-API ${manifest.modelApi} (Ente hat API $robotModelApi) und hat kein manifest.json."
      }
      return SkillCompatStatus.UNVERIFIED_NO_MANIFEST to
        "Kein manifest.json gefunden (nur Fallback-Metadaten). Vor Installation manuell prüfen."
    }

    if (manifest.modelApi > robotModelApi) {
      return SkillCompatStatus.NEEDS_FIRMWARE_UPDATE to
        "Benötigt Firmware Model-API ${manifest.modelApi} (aktuell auf der Ente: API $robotModelApi)."
    }

    if (origin == SkillOrigin.COMMUNITY && !communityAllowed) {
      return SkillCompatStatus.NEEDS_COMMUNITY_OPT_IN to
        "Community-Skill – aktiviere zuerst „Community-Skills auf der Ente erlauben“ (policy.allow_community)."
    }

    val (_, forbidden) = classifyRepoFiles(repoFiles)
    val note = if (forbidden.isNotEmpty()) {
      "Kompatibel (Model-API ${manifest.modelApi}). Hinweis: ${forbidden.size} ausführbare/Checkpoint-Datei(en) im Repo werden strikt ignoriert."
    } else {
      "Kompatibel mit deiner Microduck (Model-API ${manifest.modelApi}, ${manifest.obsDim}→${manifest.actionDim})."
    }
    return SkillCompatStatus.COMPATIBLE to note
  }

  fun validateOnnxPolicyBytes(
    bytes: ByteArray,
    expectedModelApi: Int? = null,
    expectedSha256: String? = null,
    inspector: OnnxPolicyInspector = OrtOnnxPolicyInspector,
  ): OnnxInspectionReport {
    val sizeRes = validateFileSize(bytes.size.toLong(), isOnnx = true)
    if (!sizeRes.ok) {
      return OnnxInspectionReport(false, errorDe = sizeRes.primaryMessageDe)
    }
    val shaRes = verifySha256(bytes, expectedSha256)
    if (!shaRes.ok) {
      return OnnxInspectionReport(false, errorDe = shaRes.primaryMessageDe)
    }
    return inspector.inspect(bytes, expectedModelApi)
  }

  /**
   * Validates aim/target commands (e.g. `object-grasp-v2` `[x, y, z]`) strictly by REJECTING
   * out-of-range values — NEVER silently clamping them!
   */
  fun validateAimCommand(
    command: List<Double>,
    min: List<Double>,
    max: List<Double>,
  ): ValidationResult {
    if (min.size != max.size) {
      return ValidationResult(false, listOf("Ungültige Bereichsdefinition im Manifest (min/max Länge unterschiedlich)."))
    }
    if (command.size != min.size) {
      return ValidationResult(
        false,
        listOf("Zielbefehl hat ${command.size} Werte, erwartet werden genau ${min.size} Achsen."),
      )
    }
    val axisLabels = listOf("X", "Y", "Z")
    val errors = mutableListOf<String>()
    for (i in command.indices) {
      val axis = axisLabels.getOrElse(i) { "Achse $i" }
      val v = command[i]
      if (!v.isFinite()) {
        errors.add("Zielwert auf Achse $axis ist ungültig ($v).")
        continue
      }
      if (v < min[i] || v > max[i]) {
        errors.add(
          "Zielwert auf Achse $axis ($v) liegt außerhalb des erlaubten Bereichs [${min[i]}, ${max[i]}] – Befehl abgelehnt (kein automatisches Clamping)."
        )
      }
    }
    return ValidationResult(errors.isEmpty(), errors)
  }

  /**
   * Validates all execution preconditions before sending `robot.do`.
   */
  fun validateExecutionPreconditions(
    skill: SkillCatalogItem,
    connected: Boolean,
    posture: Posture,
    mode: String,
    busy: Boolean,
    movementAllowed: Boolean,
    command: List<Double>? = null,
    holdSeconds: Double? = null,
  ): ValidationResult {
    val errors = mutableListOf<String>()

    if (!connected) {
      errors.add("Ente ist nicht verbunden.")
    }
    if (!movementAllowed) {
      errors.add("Bewegungen sind in der aktuellen Sicherheitsstufe gesperrt.")
    }
    if (busy) {
      errors.add("Die Ente führt bereits eine andere Aktion aus – bitte zuerst abwarten oder STOPP drücken.")
    }
    if (skill.compatStatus != SkillCompatStatus.COMPATIBLE) {
      errors.add("Skill „${skill.name}“ ist nicht ausführbar (${skill.compatStatus.labelDe}): ${skill.compatReasonDe}")
    }

    val manifest = skill.manifest
    if (manifest == null) {
      errors.add("Skill „${skill.name}“ besitzt kein gültiges Manifest.")
    } else {
      when (posture) {
        Posture.FALLEN, Posture.LYING, Posture.DISABLED, Posture.UNKNOWN -> {
          errors.add("Unsichere oder unbekannte Haltung (${posture.code}) – Skill wird aus Sicherheitsgründen blockiert.")
        }
        Posture.STANDING -> {
          if (manifest.entryPose == "seated") {
            errors.add("Skill „${skill.name}“ darf nur im Sitzen gestartet werden (entry_pose=seated). Bitte Ente zuerst hinsetzen.")
          }
        }
        Posture.SITTING -> {
          if (manifest.entryPose == "standing") {
            errors.add("Skill „${skill.name}“ erfordert stehende Haltung (entry_pose=standing). Bitte Ente zuerst aufstehen lassen.")
          }
        }
      }

      if (mode.equals("roller", ignoreCase = true) && manifest.entryPose == "standing" &&
        !skill.name.contains("roller", ignoreCase = true)
      ) {
        errors.add("Skill „${skill.name}“ ist für normalen Geh-Modus (walk) ausgelegt, nicht für den Rollermodus (roller).")
      }

      if (manifest.kind == "perpetual") {
        val hold = holdSeconds ?: manifest.holdSecondsDefault
        if (hold == null || !hold.isFinite() || hold <= 0.0 || hold > MAX_HOLD_SECONDS) {
          errors.add(
            "Dauer-Skill „${skill.name}“ (perpetual) benötigt eine explizite Haltedauer zwischen 0,1 s und ${MAX_HOLD_SECONDS.toInt()} s."
          )
        }
      }

      if (manifest.commandMin != null && manifest.commandMax != null) {
        val effectiveCmd = command ?: manifest.commandDefault.takeIf { it.isNotEmpty() }
        if (effectiveCmd == null) {
          errors.add("Skill „${skill.name}“ benötigt explizite Zielkoordinaten.")
        } else {
          val aimRes = validateAimCommand(effectiveCmd, manifest.commandMin, manifest.commandMax)
          if (!aimRes.ok) {
            errors.addAll(aimRes.errors)
          }
        }
      }
    }

    return ValidationResult(errors.isEmpty(), errors)
  }
}

// =================================================================================================
// 3. Hugging Face Skill Hub Client & Offline Cache
// =================================================================================================

enum class SkillSortOrder(val labelDe: String) {
  POPULARITY("Beliebtheit"),
  RECENT("Aktualität"),
  NAME("Name (A–Z)"),
}

class HuggingFaceSkillCatalog(
  private val store: KeyValueStore,
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_hf_skill_cache_v3"
    private const val KEY_CACHE_JSON = "hf_catalog_cache_v1"
    const val HF_SEARCH_URL = "https://huggingface.co/api/models?search=microduck&limit=30&full=true"

    fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build()

    /** Reads at most [maxBytes] from [stream], returning null immediately if the stream exceeds the cap. */
    internal fun readBoundedBytes(stream: InputStream, maxBytes: Long): ByteArray? {
      val out = ByteArrayOutputStream()
      val buf = ByteArray(8192)
      var total = 0L
      while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
      }
      return out.toByteArray()
    }
  }

  suspend fun fetchCatalog(
    robotModelApi: Int,
    communityAllowed: Boolean,
    installedRepoIds: Set<String> = emptySet(),
    favoriteRepoIds: Set<String> = emptySet(),
  ): Result<List<SkillCatalogItem>> = withContext(Dispatchers.IO) {
    try {
      val req = Request.Builder()
        .url(HF_SEARCH_URL)
        .header("Accept", "application/json")
        .header("User-Agent", "MicroduckAndroid/3.1")
        .build()
      httpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          return@withContext Result.failure(IOException("Hugging Face API HTTP ${resp.code}"))
        }
        val body = resp.body?.string().orEmpty()
        val items = parseSearchResponse(body, robotModelApi, communityAllowed, installedRepoIds, favoriteRepoIds)
        saveCache(items)
        Result.success(items)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  suspend fun fetchRepoDetails(
    repoId: String,
    robotModelApi: Int,
    communityAllowed: Boolean,
    installed: Boolean = false,
    favorite: Boolean = false,
  ): Result<SkillCatalogItem> = withContext(Dispatchers.IO) {
    if (!SkillSecurityValidator.isValidRepoId(repoId)) {
      return@withContext Result.failure(IllegalArgumentException("Ungültige Repository-ID: $repoId"))
    }
    try {
      val detailReq = Request.Builder()
        .url("https://huggingface.co/api/models/$repoId?blobs=true")
        .header("Accept", "application/json")
        .header("User-Agent", "MicroduckAndroid/3.1")
        .build()
      val detailBody = httpClient.newCall(detailReq).execute().use { resp ->
        if (!resp.isSuccessful) throw IOException("Hugging Face Detail API HTTP ${resp.code}")
        resp.body?.string().orEmpty()
      }
      val obj = JSONObject(detailBody)
      val sha = obj.optString("sha").takeIf { it.isNotBlank() } ?: "main"
      val files = extractSiblingPaths(obj)

      val manifestText = if (files.any { it.equals("manifest.json", ignoreCase = true) }) {
        fetchRawFile(repoId, sha, "manifest.json")
      } else null

      val manifest = if (manifestText != null) {
        PolicyManifestParser.parseManifestJson(manifestText, files)
      } else {
        val metrics = if (files.any { it.equals("preview_metrics.json", ignoreCase = true) }) {
          fetchRawFile(repoId, sha, "preview_metrics.json")
        } else null
        val motion = if (files.any { it.equals("motion_spec.json", ignoreCase = true) }) {
          fetchRawFile(repoId, sha, "motion_spec.json")
        } else null
        PolicyManifestParser.parseFallbackFromRepoMetadata(repoId, metrics, motion, files)
      }

      val item = buildCatalogItemFromJson(
        obj = obj,
        manifest = manifest,
        robotModelApi = robotModelApi,
        communityAllowed = communityAllowed,
        installed = installed,
        favorite = favorite,
      )
      Result.success(item)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private fun fetchRawFile(repoId: String, sha: String, relPath: String): String? {
    if (!SkillSecurityValidator.isSafeRepoRelativePath(relPath)) return null
    val req = Request.Builder()
      .url("https://huggingface.co/$repoId/resolve/$sha/$relPath")
      .header("User-Agent", "MicroduckAndroid/3.1")
      .build()
    return try {
      httpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return null
        val body = resp.body ?: return null
        val cl = body.contentLength()
        if (cl > SkillSecurityValidator.MAX_METADATA_BYTES) return null
        val bytes = body.byteStream().use { stream ->
          readBoundedBytes(stream, SkillSecurityValidator.MAX_METADATA_BYTES)
        } ?: return null
        String(bytes, Charsets.UTF_8)
      }
    } catch (_: Exception) {
      null
    }
  }

  fun parseSearchResponse(
    jsonStr: String,
    robotModelApi: Int,
    communityAllowed: Boolean,
    installedRepoIds: Set<String> = emptySet(),
    favoriteRepoIds: Set<String> = emptySet(),
  ): List<SkillCatalogItem> {
    val arr = JSONArray(jsonStr)
    val result = mutableListOf<SkillCatalogItem>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val repoId = obj.optString("id").ifBlank { obj.optString("modelId") }.trim()
      if (!SkillSecurityValidator.isValidRepoId(repoId)) continue
      val files = extractSiblingPaths(obj)
      val fallbackManifest = PolicyManifestParser.parseFallbackFromRepoMetadata(repoId, repoFiles = files)
      result.add(
        buildCatalogItemFromJson(
          obj = obj,
          manifest = fallbackManifest,
          robotModelApi = robotModelApi,
          communityAllowed = communityAllowed,
          installed = repoId in installedRepoIds,
          favorite = repoId in favoriteRepoIds,
        )
      )
    }
    return result
  }

  fun buildCatalogItemFromJson(
    obj: JSONObject,
    manifest: PolicyManifest?,
    robotModelApi: Int,
    communityAllowed: Boolean,
    installed: Boolean = false,
    favorite: Boolean = false,
  ): SkillCatalogItem {
    val repoId = obj.optString("id").ifBlank { obj.optString("modelId") }.trim()
    val author = obj.optString("author").takeIf { it.isNotBlank() } ?: repoId.substringBefore('/')
    val origin = if (author.equals("pollen-robotics", ignoreCase = true)) {
      SkillOrigin.OFFICIAL
    } else {
      SkillOrigin.COMMUNITY
    }
    val sha = obj.optString("sha").takeIf { it.isNotBlank() }
    val downloads = if (obj.has("downloads") && !obj.isNull("downloads")) obj.optInt("downloads") else null
    val likes = if (obj.has("likes") && !obj.isNull("likes")) obj.optInt("likes") else null
    val lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() }
    val cardData = obj.optJSONObject("cardData")
    val license = cardData?.optString("license")?.takeIf { it.isNotBlank() }
      ?: extractLicenseTag(obj.optJSONArray("tags"))

    val files = extractSiblingPaths(obj)
    val (_, forbiddenFiles) = SkillSecurityValidator.classifyRepoFiles(files)
    val onnxSibling = findOnnxSibling(obj, manifest?.onnxFile)
    val onnxFilename = onnxSibling?.first ?: manifest?.onnxFile
    val onnxSizeBytes = onnxSibling?.second
    val onnxSha256 = onnxSibling?.third ?: manifest?.onnxSha256

    val previewRel = manifest?.previewPath ?: PolicyManifestParser.resolvePreviewPath(files)
    val previewUrl = if (previewRel != null) {
      "https://huggingface.co/$repoId/resolve/${sha ?: "main"}/$previewRel"
    } else null

    val (compatStatus, compatReason) = SkillSecurityValidator.validateManifestCompatibility(
      manifest = manifest,
      origin = origin,
      robotModelApi = robotModelApi,
      communityAllowed = communityAllowed,
      repoFiles = files,
    )

    val hwVerif = when (manifest?.testedOnHardware) {
      true -> HardwareVerification.TESTED_ON_HARDWARE
      false -> HardwareVerification.SIMULATION_ONLY
      null -> HardwareVerification.UNKNOWN
    }

    val category = inferCategory(repoId, manifest)
    val desc = cardData?.optString("summary")?.takeIf { it.isNotBlank() }
      ?: "Microduck-Skill „${manifest?.name ?: repoId.substringAfter('/')}“ von $author."

    return SkillCatalogItem(
      repoId = repoId,
      name = manifest?.name ?: repoId.substringAfter('/'),
      author = author,
      descriptionDe = desc,
      category = category,
      sha = sha,
      downloads = downloads,
      likes = likes,
      lastModified = lastModified,
      license = license,
      previewUrl = previewUrl,
      onnxFilename = onnxFilename,
      onnxSizeBytes = onnxSizeBytes,
      onnxSha256 = onnxSha256,
      manifest = manifest,
      origin = origin,
      compatStatus = compatStatus,
      compatReasonDe = compatReason,
      hwVerification = hwVerif,
      hasForbiddenFiles = forbiddenFiles.isNotEmpty(),
      forbiddenFiles = forbiddenFiles,
      installed = installed,
      favorite = favorite,
    )
  }

  fun filterAndSort(
    items: List<SkillCatalogItem>,
    query: String = "",
    author: String? = null,
    category: String? = null,
    onlyOfficial: Boolean = false,
    onlyCommunity: Boolean = false,
    onlyCompatible: Boolean = false,
    onlyInstalled: Boolean = false,
    onlyFavorites: Boolean = false,
    sortBy: SkillSortOrder = SkillSortOrder.POPULARITY,
  ): List<SkillCatalogItem> {
    val q = query.trim().lowercase()
    val filtered = items.filter { item ->
      val matchQuery = q.isEmpty() ||
        item.name.lowercase().contains(q) ||
        item.repoId.lowercase().contains(q) ||
        item.author.lowercase().contains(q) ||
        item.descriptionDe.lowercase().contains(q)
      val matchAuthor = author.isNullOrBlank() || item.author.equals(author, ignoreCase = true)
      val matchCategory = category.isNullOrBlank() || item.category.equals(category, ignoreCase = true)
      val matchOfficial = !onlyOfficial || item.origin == SkillOrigin.OFFICIAL
      val matchCommunity = !onlyCommunity || item.origin == SkillOrigin.COMMUNITY
      val matchCompat = !onlyCompatible || item.compatStatus == SkillCompatStatus.COMPATIBLE
      val matchInstalled = !onlyInstalled || item.installed
      val matchFav = !onlyFavorites || item.favorite
      matchQuery && matchAuthor && matchCategory && matchOfficial && matchCommunity &&
        matchCompat && matchInstalled && matchFav
    }

    return when (sortBy) {
      SkillSortOrder.POPULARITY -> filtered.sortedWith(
        compareByDescending<SkillCatalogItem> { (it.likes ?: -1) * 10 + (it.downloads ?: -1) }
          .thenBy { it.name.lowercase() }
      )
      SkillSortOrder.RECENT -> filtered.sortedWith(
        compareByDescending<SkillCatalogItem> { it.lastModified ?: "" }
          .thenBy { it.name.lowercase() }
      )
      SkillSortOrder.NAME -> filtered.sortedBy { it.name.lowercase() }
    }
  }

  fun loadCachedCatalog(): List<SkillCatalogItem> {
    val raw = store.getString(KEY_CACHE_JSON) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          add(
            SkillCatalogItem(
              repoId = o.optString("repoId"),
              name = o.optString("name"),
              author = o.optString("author"),
              descriptionDe = o.optString("descriptionDe"),
              category = o.optString("category", "Trick"),
              sha = o.optString("sha").takeIf { it.isNotBlank() },
              downloads = if (o.has("downloads") && !o.isNull("downloads")) o.optInt("downloads") else null,
              likes = if (o.has("likes") && !o.isNull("likes")) o.optInt("likes") else null,
              lastModified = o.optString("lastModified").takeIf { it.isNotBlank() },
              license = o.optString("license").takeIf { it.isNotBlank() },
              previewUrl = o.optString("previewUrl").takeIf { it.isNotBlank() },
              onnxFilename = o.optString("onnxFilename").takeIf { it.isNotBlank() },
              onnxSizeBytes = if (o.has("onnxSizeBytes") && !o.isNull("onnxSizeBytes")) o.optLong("onnxSizeBytes") else null,
              onnxSha256 = o.optString("onnxSha256").takeIf { it.isNotBlank() },
              manifest = null,
              origin = runCatching { SkillOrigin.valueOf(o.optString("origin")) }.getOrDefault(SkillOrigin.COMMUNITY),
              compatStatus = runCatching { SkillCompatStatus.valueOf(o.optString("compatStatus")) }
                .getOrDefault(SkillCompatStatus.UNVERIFIED_NO_MANIFEST),
              compatReasonDe = o.optString("compatReasonDe"),
              hwVerification = runCatching { HardwareVerification.valueOf(o.optString("hwVerification")) }
                .getOrDefault(HardwareVerification.UNKNOWN),
              hasForbiddenFiles = o.optBoolean("hasForbiddenFiles", false),
              installed = o.optBoolean("installed", false),
              favorite = o.optBoolean("favorite", false),
            )
          )
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun saveCache(items: List<SkillCatalogItem>) {
    val arr = JSONArray()
    for (item in items) {
      arr.put(
        JSONObject().apply {
          put("repoId", item.repoId)
          put("name", item.name)
          put("author", item.author)
          put("descriptionDe", item.descriptionDe)
          put("category", item.category)
          if (item.sha != null) put("sha", item.sha)
          if (item.downloads != null) put("downloads", item.downloads)
          if (item.likes != null) put("likes", item.likes)
          if (item.lastModified != null) put("lastModified", item.lastModified)
          if (item.license != null) put("license", item.license)
          if (item.previewUrl != null) put("previewUrl", item.previewUrl)
          if (item.onnxFilename != null) put("onnxFilename", item.onnxFilename)
          if (item.onnxSizeBytes != null) put("onnxSizeBytes", item.onnxSizeBytes)
          if (item.onnxSha256 != null) put("onnxSha256", item.onnxSha256)
          put("origin", item.origin.name)
          put("compatStatus", item.compatStatus.name)
          put("compatReasonDe", item.compatReasonDe)
          put("hwVerification", item.hwVerification.name)
          put("hasForbiddenFiles", item.hasForbiddenFiles)
          put("installed", item.installed)
          put("favorite", item.favorite)
        }
      )
    }
    store.putString(KEY_CACHE_JSON, arr.toString())
  }

  private fun extractSiblingPaths(obj: JSONObject): List<String> {
    val siblings = obj.optJSONArray("siblings") ?: return emptyList()
    return buildList(siblings.length()) {
      for (i in 0 until siblings.length()) {
        val s = siblings.optJSONObject(i) ?: continue
        val path = s.optString("rfilename").trim()
        if (path.isNotEmpty()) add(path)
      }
    }
  }

  private fun findOnnxSibling(obj: JSONObject, preferred: String?): Triple<String, Long?, String?>? {
    val siblings = obj.optJSONArray("siblings") ?: return null
    var fallback: Triple<String, Long?, String?>? = null
    for (i in 0 until siblings.length()) {
      val s = siblings.optJSONObject(i) ?: continue
      val path = s.optString("rfilename").trim()
      if (!path.lowercase().endsWith(".onnx")) continue
      val lfs = s.optJSONObject("lfs")
      val size = when {
        lfs != null && lfs.has("size") -> lfs.optLong("size")
        s.has("size") -> s.optLong("size")
        else -> null
      }
      val sha256 = lfs?.optString("sha256")?.takeIf { it.isNotBlank() }
        ?: s.optString("blobId").takeIf { it.length == 64 }
      val candidate = Triple(path, size, sha256)
      if (preferred != null && path.equals(preferred, ignoreCase = true)) return candidate
      if (fallback == null) fallback = candidate
    }
    return fallback
  }

  private fun extractLicenseTag(tags: JSONArray?): String? {
    if (tags == null) return null
    for (i in 0 until tags.length()) {
      val t = tags.optString(i)
      if (t.startsWith("license:", ignoreCase = true)) {
        return t.substringAfter(':').trim().takeIf { it.isNotEmpty() }
      }
    }
    return null
  }

  private fun inferCategory(repoId: String, manifest: PolicyManifest?): String {
    val lower = repoId.lowercase()
    return when {
      lower.contains("grasp") || lower.contains("pick") -> "Greifen"
      lower.contains("bow") || lower.contains("greet") -> "Begrüßung"
      manifest?.entryPose == "seated" || lower.contains("scoot") -> "Sitz-Tricks"
      lower.contains("kick") || lower.contains("soccer") -> "Sport & Spiel"
      manifest?.kind == "perpetual" -> "Dauer-Aktion"
      else -> "Trick"
    }
  }
}

// =================================================================================================
// 4. Per-Duck Installed Skill Registry & Safe Execution
// =================================================================================================

data class InstalledSkillRecord(
  val skillId: String,
  val repoId: String?,
  val name: String,
  val origin: SkillOrigin,
  val entryPose: String,
  val kind: String,
  val modelApi: Int,
  val installedAtMs: Long,
  val onnxSha256: String?,
  val orderIndex: Int = 0,
  val favorite: Boolean = false,
)

data class InstallProgress(
  val step: Int,
  val totalSteps: Int = 12,
  val labelDe: String,
)

class SkillRegistryStore(
  private val store: KeyValueStore,
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_skill_registry_v3"

    /**
     * Parses exact skill identifiers from a `robot.skills` RPC reply across
     * `skills`, `installed`, `custom`, `built_in`, and `builtin` JSON arrays
     * (never raw substring matching).
     */
    internal fun parseSkillNamesFromRpc(res: JSONObject): Set<String> {
      val names = LinkedHashSet<String>()
      val arrayKeys = listOf("skills", "installed", "custom", "built_in", "builtin")
      for (key in arrayKeys) {
        val arr = res.optJSONArray(key) ?: continue
        for (i in 0 until arr.length()) {
          when (val entry = arr.opt(i)) {
            is String -> entry.trim().takeIf { it.isNotEmpty() }?.let { names.add(it) }
            is JSONObject -> {
              val n = entry.optString("name").trim().ifEmpty { entry.optString("id").trim() }
              if (n.isNotEmpty()) names.add(n)
            }
          }
        }
      }
      return names
    }
  }

  fun listInstalled(duckId: String): List<InstalledSkillRecord> {
    val raw = store.getString(DuckScopeKeys.scoped(duckId, "installed_skills")) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      val favs = getFavorites(duckId)
      buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val skillId = o.optString("skillId").trim()
          if (skillId.isEmpty()) continue
          add(
            InstalledSkillRecord(
              skillId = skillId,
              repoId = o.optString("repoId").takeIf { it.isNotBlank() },
              name = o.optString("name", skillId),
              origin = runCatching { SkillOrigin.valueOf(o.optString("origin")) }.getOrDefault(SkillOrigin.COMMUNITY),
              entryPose = o.optString("entryPose", "standing"),
              kind = o.optString("kind", "episodic"),
              modelApi = o.optInt("modelApi", 1),
              installedAtMs = o.optLong("installedAtMs", 0L),
              onnxSha256 = o.optString("onnxSha256").takeIf { it.isNotBlank() },
              orderIndex = o.optInt("orderIndex", i),
              favorite = skillId in favs,
            )
          )
        }
      }.sortedWith(compareBy<InstalledSkillRecord> { it.orderIndex }.thenBy { it.name.lowercase() })
    } catch (_: Exception) {
      emptyList()
    }
  }

  fun getFavorites(duckId: String): Set<String> {
    val raw = store.getString(DuckScopeKeys.scoped(duckId, "favorite_skills")) ?: return emptySet()
    return try {
      val arr = JSONArray(raw)
      buildSet {
        for (i in 0 until arr.length()) {
          val id = arr.optString(i).trim()
          if (id.isNotEmpty()) add(id)
        }
      }
    } catch (_: Exception) {
      emptySet()
    }
  }

  fun toggleFavorite(duckId: String, skillId: String): Boolean {
    val favs = getFavorites(duckId).toMutableSet()
    val nowFav = if (skillId in favs) {
      favs.remove(skillId)
      false
    } else {
      favs.add(skillId)
      true
    }
    val arr = JSONArray()
    favs.forEach { arr.put(it) }
    store.putString(DuckScopeKeys.scoped(duckId, "favorite_skills"), arr.toString())
    return nowFav
  }

  fun reorderSkills(duckId: String, orderedSkillIds: List<String>) {
    val current = listInstalled(duckId).associateBy { it.skillId }
    val reordered = mutableListOf<InstalledSkillRecord>()
    var idx = 0
    for (id in orderedSkillIds) {
      current[id]?.let { reordered.add(it.copy(orderIndex = idx++)) }
    }
    for (rec in current.values) {
      if (reordered.none { it.skillId == rec.skillId }) {
        reordered.add(rec.copy(orderIndex = idx++))
      }
    }
    persistInstalled(duckId, reordered)
  }

  fun registerLocalImport(
    duckId: String,
    name: String,
    onnxBytes: ByteArray,
    manifest: PolicyManifest?,
    robotModelApi: Int,
    inspector: OnnxPolicyInspector = OrtOnnxPolicyInspector,
    nowMs: Long = System.currentTimeMillis(),
  ): Result<InstalledSkillRecord> {
    val report = SkillSecurityValidator.validateOnnxPolicyBytes(
      bytes = onnxBytes,
      expectedModelApi = robotModelApi,
      expectedSha256 = manifest?.onnxSha256,
      inspector = inspector,
    )
    if (!report.ok) {
      return Result.failure(IllegalArgumentException(report.errorDe ?: "ONNX-Validierung fehlgeschlagen."))
    }
    val skillId = name.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_").ifBlank { "custom_skill" }
    val record = InstalledSkillRecord(
      skillId = skillId,
      repoId = null,
      name = name.trim().ifBlank { skillId },
      origin = SkillOrigin.CUSTOM_IMPORT,
      entryPose = manifest?.entryPose ?: "standing",
      kind = manifest?.kind ?: "episodic",
      modelApi = report.inferredModelApi ?: manifest?.modelApi ?: 1,
      installedAtMs = nowMs,
      onnxSha256 = SkillSecurityValidator.computeSha256Hex(onnxBytes),
      orderIndex = listInstalled(duckId).size,
    )
    upsertRecord(duckId, record)
    return Result.success(record)
  }

  /**
   * 12-step verified installation from Hugging Face via `policy.fetch` + `robot.setSkill`
   * + read-back check via `robot.skills`. NEVER starts motion automatically after install.
   */
  suspend fun installFromHub(
    duckId: String,
    item: SkillCatalogItem,
    client: PollenWifiLaneClient,
    robotModelApi: Int,
    communityAllowed: Boolean,
    onProgress: (InstallProgress) -> Unit = {},
  ): Result<InstalledSkillRecord> = installFromHub(
    duckId = duckId,
    item = item,
    rpc = PollenWifiRpcAdapter(client),
    robotModelApi = robotModelApi,
    communityAllowed = communityAllowed,
    onProgress = onProgress,
  )

  suspend fun installFromHub(
    duckId: String,
    item: SkillCatalogItem,
    rpc: RobotRpcClient,
    robotModelApi: Int,
    communityAllowed: Boolean,
    onProgress: (InstallProgress) -> Unit = {},
    nowMs: Long = System.currentTimeMillis(),
  ): Result<InstalledSkillRecord> {
    onProgress(InstallProgress(1, 12, "Repository-Kennung prüfen …"))
    if (!SkillSecurityValidator.isValidRepoId(item.repoId)) {
      return Result.failure(IllegalArgumentException("Ungültige Repository-ID: ${item.repoId}"))
    }

    onProgress(InstallProgress(2, 12, "Dateiliste auf verbotene Formate prüfen …"))
    val onnxFile = item.onnxFilename
    if (onnxFile.isNullOrBlank() || !SkillSecurityValidator.isSafeRepoRelativePath(onnxFile) ||
      !onnxFile.lowercase().endsWith(".onnx")
    ) {
      return Result.failure(IllegalArgumentException("Kein sicherer .onnx-Dateipfad im Skill gefunden."))
    }

    onProgress(InstallProgress(3, 12, "Manifest-Schema prüfen …"))
    val (compat, compatReason) = SkillSecurityValidator.validateManifestCompatibility(
      manifest = item.manifest,
      origin = item.origin,
      robotModelApi = robotModelApi,
      communityAllowed = communityAllowed,
      repoFiles = listOf(onnxFile) + item.forbiddenFiles,
    )

    onProgress(InstallProgress(4, 12, "Firmware-API & Community-Freigabe prüfen …"))
    if (compat != SkillCompatStatus.COMPATIBLE) {
      return Result.failure(IllegalStateException("Installation blockiert (${compat.labelDe}): $compatReason"))
    }

    onProgress(InstallProgress(5, 12, "Dateigröße & Integritätsdaten prüfen …"))
    item.onnxSizeBytes?.let { size ->
      val sizeRes = SkillSecurityValidator.validateFileSize(size, isOnnx = true)
      if (!sizeRes.ok) {
        return Result.failure(IllegalArgumentException(sizeRes.primaryMessageDe))
      }
    }

    onProgress(InstallProgress(6, 12, "Verbindung zur Microduck prüfen …"))
    if (!rpc.isConnected) {
      return Result.failure(IOException("Keine Verbindung zur Microduck."))
    }

    onProgress(InstallProgress(7, 12, "Policy über policy.fetch auf die Ente laden …"))
    val fetchParams = JSONObject().apply {
      put("repo_id", item.repoId)
      if (item.sha != null) put("revision", item.sha)
      put("file", onnxFile)
    }
    val fetchRes = rpc.call("policy.fetch", fetchParams, timeoutMs = 20_000L)
    if (fetchRes.isFailure) {
      return Result.failure(fetchRes.exceptionOrNull() ?: IOException("policy.fetch fehlgeschlagen"))
    }
    val fetchObj = fetchRes.getOrThrow()
    if (!PollenWifiLaneClient.isAccepted(fetchObj)) {
      return Result.failure(
        IOException(PollenWifiLaneClient.rejectionReason(fetchObj, "policy.fetch vom Roboter abgelehnt"))
      )
    }

    onProgress(InstallProgress(8, 12, "Skill über robot.setSkill registrieren …"))
    val skillName = item.manifest?.name ?: item.name
    val setParams = JSONObject().apply {
      put("name", skillName)
      put("repo_id", item.repoId)
      put("entry_pose", item.manifest?.entryPose ?: "standing")
      put("kind", item.manifest?.kind ?: "episodic")
    }
    val setRes = rpc.call("robot.setSkill", setParams)
    if (setRes.isFailure) {
      runCatching { rpc.call("robot.removeSkill", JSONObject().put("name", skillName)) }
      return Result.failure(setRes.exceptionOrNull() ?: IOException("robot.setSkill fehlgeschlagen"))
    }
    val setObj = setRes.getOrThrow()
    if (!PollenWifiLaneClient.isAccepted(setObj)) {
      runCatching { rpc.call("robot.removeSkill", JSONObject().put("name", skillName)) }
      return Result.failure(
        IOException(PollenWifiLaneClient.rejectionReason(setObj, "robot.setSkill vom Roboter abgelehnt"))
      )
    }

    onProgress(InstallProgress(9, 12, "Installation über robot.skills verifizieren …"))
    val verifyRes = rpc.call("robot.skills")
    if (verifyRes.isFailure) {
      runCatching { rpc.call("robot.removeSkill", JSONObject().put("name", skillName)) }
      return Result.failure(IOException("Skill konnte nicht über robot.skills verifiziert werden."))
    }
    val reportedSkills = parseSkillNamesFromRpc(verifyRes.getOrThrow())
    if (skillName !in reportedSkills) {
      runCatching { rpc.call("robot.removeSkill", JSONObject().put("name", skillName)) }
      return Result.failure(IOException("Skill „$skillName“ erscheint nicht in robot.skills nach der Installation."))
    }

    onProgress(InstallProgress(10, 12, "Lokale Enten-Datenbank aktualisieren …"))
    val record = InstalledSkillRecord(
      skillId = skillName,
      repoId = item.repoId,
      name = skillName,
      origin = item.origin,
      entryPose = item.manifest?.entryPose ?: "standing",
      kind = item.manifest?.kind ?: "episodic",
      modelApi = item.manifest?.modelApi ?: 1,
      installedAtMs = nowMs,
      onnxSha256 = item.onnxSha256,
      orderIndex = listInstalled(duckId).size,
      favorite = skillName in getFavorites(duckId),
    )
    upsertRecord(duckId, record)

    onProgress(InstallProgress(11, 12, "Favoriten & Reihenfolge sichern …"))
    // State already persisted cleanly per duckId.

    onProgress(InstallProgress(12, 12, "Fertig – Skill installiert (kein automatischer Start)."))
    return Result.success(record)
  }

  suspend fun uninstallSkill(
    duckId: String,
    skillId: String,
    rpc: RobotRpcClient,
  ): Result<Unit> {
    if (!rpc.isConnected) {
      return Result.failure(IOException("Keine Verbindung zur Microduck."))
    }
    val res = rpc.call("robot.removeSkill", JSONObject().put("name", skillId))
    if (res.isFailure) {
      return Result.failure(res.exceptionOrNull() ?: IOException("robot.removeSkill fehlgeschlagen"))
    }
    val remaining = listInstalled(duckId).filterNot { it.skillId == skillId }
    persistInstalled(duckId, remaining)
    return Result.success(Unit)
  }

  /**
   * Executes a skill once via `robot.do` after full precondition & range verification.
   * Never auto-retries on disconnect or failure.
   */
  suspend fun executeSkill(
    duckId: String,
    item: SkillCatalogItem,
    rpc: RobotRpcClient,
    posture: Posture,
    mode: String,
    busy: Boolean,
    movementAllowed: Boolean,
    arbiter: ControlPriorityArbiter,
    command: List<Double>? = null,
    holdSeconds: Double? = null,
    nowMs: Long = System.currentTimeMillis(),
  ): Result<JSONObject> {
    val pre = SkillSecurityValidator.validateExecutionPreconditions(
      skill = item,
      connected = rpc.isConnected,
      posture = posture,
      mode = mode,
      busy = busy,
      movementAllowed = movementAllowed,
      command = command,
      holdSeconds = holdSeconds,
    )
    if (!pre.ok) {
      return Result.failure(IllegalStateException(pre.primaryMessageDe))
    }
    if (!arbiter.claim(ControlPriority.EXPLICIT_SKILL, nowMs)) {
      return Result.failure(IllegalStateException("Skill blockiert – manuelle Steuerung oder STOPP hat Vorrang."))
    }
    return try {
      val params = JSONObject().apply {
        put("skill", item.name)
        if (command != null) {
          put("command", JSONArray(command))
        }
        val effectiveHold = holdSeconds ?: item.manifest?.holdSecondsDefault
        if (item.manifest?.kind == "perpetual" && effectiveHold != null) {
          put("hold_s", effectiveHold)
        }
      }
      val callRes = rpc.call("robot.do", params)
      if (callRes.isSuccess && !PollenWifiLaneClient.isAccepted(callRes.getOrThrow())) {
        Result.failure(
          IOException(
            PollenWifiLaneClient.rejectionReason(
              callRes.getOrThrow(),
              "Skill „${item.name}“ vom Roboter abgelehnt (accepted=false).",
            )
          )
        )
      } else {
        callRes
      }
    } finally {
      arbiter.release(ControlPriority.EXPLICIT_SKILL)
    }
  }

  private fun upsertRecord(duckId: String, record: InstalledSkillRecord) {
    val current = listInstalled(duckId).filterNot { it.skillId == record.skillId }.toMutableList()
    current.add(record)
    persistInstalled(duckId, current)
  }

  private fun persistInstalled(duckId: String, records: List<InstalledSkillRecord>) {
    val arr = JSONArray()
    for (r in records) {
      arr.put(
        JSONObject().apply {
          put("skillId", r.skillId)
          if (r.repoId != null) put("repoId", r.repoId)
          put("name", r.name)
          put("origin", r.origin.name)
          put("entryPose", r.entryPose)
          put("kind", r.kind)
          put("modelApi", r.modelApi)
          put("installedAtMs", r.installedAtMs)
          if (r.onnxSha256 != null) put("onnxSha256", r.onnxSha256)
          put("orderIndex", r.orderIndex)
        }
      )
    }
    store.putString(DuckScopeKeys.scoped(duckId, "installed_skills"), arr.toString())
  }
}

// =================================================================================================
// 5. Controller Binding Configurator & Profiles with Automatic Rollback
// =================================================================================================

data class PadButtonBinding(
  val button: String,
  val skill: String,
  val overridden: Boolean = false,
  val errorDe: String? = null,
  val missingSkill: Boolean = false,
)

data class ControllerProfile(
  val id: String,
  val name: String,
  val bindings: Map<String, String>,
  val isBuiltIn: Boolean = false,
)

data class ProfileApplyResult(
  val ok: Boolean,
  val rolledBack: Boolean = false,
  val verifiedBindings: List<PadButtonBinding> = emptyList(),
  val messageDe: String,
)

class ControllerConfigManager(
  private val store: KeyValueStore,
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_controller_profiles_v3"

    val BUILT_IN_PROFILES: List<ControllerProfile> = listOf(
      ControllerProfile(
        id = "builtin_standard",
        name = "Standard",
        bindings = mapOf(
          "a" to "sit_toggle",
          "b" to "ground_pick",
          "x" to "",
          "y" to "excited",
          "lb" to "yes",
          "rb" to "no",
        ),
        isBuiltIn = true,
      ),
      ControllerProfile(
        id = "builtin_haustier",
        name = "Haustier",
        bindings = mapOf(
          "a" to "sit_toggle",
          "b" to "excited",
          "x" to "yes",
          "y" to "no",
          "lb" to "yes",
          "rb" to "ground_pick",
        ),
        isBuiltIn = true,
      ),
      ControllerProfile(
        id = "builtin_tricks",
        name = "Tricks",
        bindings = mapOf(
          "a" to "sit_toggle",
          "b" to "ground_pick",
          "x" to "excited",
          "y" to "yes",
          "lb" to "no",
          "rb" to "excited",
        ),
        isBuiltIn = true,
      ),
      ControllerProfile(
        id = "builtin_spielen",
        name = "Spielen",
        bindings = mapOf(
          "a" to "sit_toggle",
          "b" to "ground_pick",
          "x" to "kick_left",
          "y" to "excited",
          "lb" to "kick_left",
          "rb" to "kick_right",
        ),
        isBuiltIn = true,
      ),
    )
  }

  fun isBindableButton(button: String): Boolean =
    button.trim().lowercase() in ControllerSpecCatalog.bindableLogicalKeys

  suspend fun readBindings(
    rpc: RobotRpcClient,
    availableSkills: Set<String> = emptySet(),
  ): Result<List<PadButtonBinding>> {
    if (!rpc.isConnected) {
      return Result.failure(IOException("Keine Verbindung zur Microduck."))
    }
    val res = rpc.call("pad.bindings")
    if (res.isFailure) {
      return Result.failure(res.exceptionOrNull() ?: IOException("pad.bindings fehlgeschlagen"))
    }
    val obj = res.getOrThrow()
    val mapObj = obj.optJSONObject("bindings") ?: obj
    val list = ControllerSpecCatalog.bindableLogicalKeys.map { btn ->
      val skill = mapObj.optString(btn, ControllerSpecCatalog.defaultBindings[btn] ?: "").trim()
      val defaultSkill = ControllerSpecCatalog.defaultBindings[btn] ?: ""
      val missing = skill.isNotEmpty() && availableSkills.isNotEmpty() && skill !in availableSkills
      PadButtonBinding(
        button = btn,
        skill = skill,
        overridden = skill != defaultSkill,
        errorDe = if (missing) "Zugewiesener Skill „$skill“ ist auf dieser Ente nicht vorhanden." else null,
        missingSkill = missing,
      )
    }
    return Result.success(list)
  }

  suspend fun bindButton(
    rpc: RobotRpcClient,
    button: String,
    skill: String,
    availableSkills: Set<String> = emptySet(),
  ): Result<PadButtonBinding> {
    val cleanBtn = button.trim().lowercase()
    if (!isBindableButton(cleanBtn)) {
      return Result.failure(
        IllegalArgumentException(
          "Taste „$button“ ist sicherheitsgeschützt und darf nicht umbelegt werden (nur a, b, x, y, lb, rb)."
        )
      )
    }
    val cleanSkill = skill.trim()
    if (cleanSkill.isNotEmpty() && availableSkills.isNotEmpty() && cleanSkill !in availableSkills) {
      return Result.failure(
        IllegalArgumentException("Skill „$cleanSkill“ ist auf der Microduck nicht installiert.")
      )
    }
    if (!rpc.isConnected) {
      return Result.failure(IOException("Keine Verbindung zur Microduck."))
    }
    val params = JSONObject().apply {
      put("button", cleanBtn)
      put("skill", cleanSkill)
    }
    val res = rpc.call("pad.bind", params)
    if (res.isFailure) {
      return Result.failure(res.exceptionOrNull() ?: IOException("pad.bind fehlgeschlagen"))
    }
    val resObj = res.getOrThrow()
    if (!PollenWifiLaneClient.isAccepted(resObj)) {
      return Result.failure(
        IOException(
          PollenWifiLaneClient.rejectionReason(
            resObj,
            "pad.bind für Taste „$cleanBtn“ vom Roboter abgelehnt (accepted=false).",
          )
        )
      )
    }
    val defaultSkill = ControllerSpecCatalog.defaultBindings[cleanBtn] ?: ""
    return Result.success(
      PadButtonBinding(
        button = cleanBtn,
        skill = cleanSkill,
        overridden = cleanSkill != defaultSkill,
      )
    )
  }

  suspend fun resetButton(rpc: RobotRpcClient, button: String): Result<PadButtonBinding> {
    val cleanBtn = button.trim().lowercase()
    val defaultSkill = ControllerSpecCatalog.defaultBindings[cleanBtn]
      ?: return Result.failure(IllegalArgumentException("Taste „$button“ ist nicht umbelegbar."))
    return bindButton(rpc, cleanBtn, defaultSkill)
  }

  suspend fun resetAllButtons(rpc: RobotRpcClient): Result<List<PadButtonBinding>> {
    val out = mutableListOf<PadButtonBinding>()
    for (btn in ControllerSpecCatalog.bindableLogicalKeys) {
      val r = resetButton(rpc, btn)
      if (r.isFailure) return Result.failure(r.exceptionOrNull()!!)
      out.add(r.getOrThrow())
    }
    return Result.success(out)
  }

  fun listProfiles(duckId: String): List<ControllerProfile> =
    BUILT_IN_PROFILES + loadCustomProfiles(duckId)

  fun createProfile(
    duckId: String,
    name: String,
    bindings: Map<String, String>,
  ): Result<ControllerProfile> {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("Profilname darf nicht leer sein."))
    val invalidKey = bindings.keys.firstOrNull { !isBindableButton(it) }
    if (invalidKey != null) {
      return Result.failure(
        IllegalArgumentException("Taste „$invalidKey“ darf nicht in einem Controller-Profil belegt werden.")
      )
    }
    val normalized = ControllerSpecCatalog.bindableLogicalKeys.associateWith { k ->
      bindings[k]?.trim() ?: ControllerSpecCatalog.defaultBindings[k] ?: ""
    }
    val profile = ControllerProfile(
      id = "custom_${UUID.randomUUID().toString().take(8)}",
      name = cleanName,
      bindings = normalized,
      isBuiltIn = false,
    )
    val custom = loadCustomProfiles(duckId) + profile
    persistCustomProfiles(duckId, custom)
    return Result.success(profile)
  }

  fun renameProfile(duckId: String, profileId: String, newName: String): Result<ControllerProfile> {
    val clean = newName.trim()
    if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Neuer Profilname darf nicht leer sein."))
    val custom = loadCustomProfiles(duckId)
    val target = custom.firstOrNull { it.id == profileId }
      ?: return Result.failure(IllegalArgumentException("Eigenes Profil „$profileId“ nicht gefunden (Standardprofile sind geschützt)."))
    val updated = target.copy(name = clean)
    persistCustomProfiles(duckId, custom.map { if (it.id == profileId) updated else it })
    return Result.success(updated)
  }

  fun duplicateProfile(duckId: String, profileId: String, newName: String? = null): Result<ControllerProfile> {
    val source = listProfiles(duckId).firstOrNull { it.id == profileId }
      ?: return Result.failure(IllegalArgumentException("Profil „$profileId“ nicht gefunden."))
    return createProfile(duckId, newName?.takeIf { it.isNotBlank() } ?: "${source.name} (Kopie)", source.bindings)
  }

  fun deleteProfile(duckId: String, profileId: String): Boolean {
    if (BUILT_IN_PROFILES.any { it.id == profileId }) return false
    val custom = loadCustomProfiles(duckId)
    val filtered = custom.filterNot { it.id == profileId }
    if (filtered.size == custom.size) return false
    persistCustomProfiles(duckId, filtered)
    return true
  }

  /**
   * Transactional profile application:
   * 1. Pre-check all buttons & available skills
   * 2. Backup current bindings via `pad.bindings`
   * 3. Write all 6 buttons via `pad.bind`
   * 4. Verify read-back via `pad.bindings`
   * 5. Automatic rollback to backup on ANY write or verification error!
   */
  suspend fun applyProfile(
    duckId: String,
    profileId: String,
    rpc: RobotRpcClient,
    availableSkills: Set<String> = emptySet(),
  ): ProfileApplyResult {
    val profile = listProfiles(duckId).firstOrNull { it.id == profileId }
      ?: return ProfileApplyResult(false, messageDe = "Profil „$profileId“ nicht gefunden.")

    // 1. Pre-check
    for ((btn, skill) in profile.bindings) {
      if (!isBindableButton(btn)) {
        return ProfileApplyResult(false, messageDe = "Ungültige/geschützte Taste „$btn“ im Profil.")
      }
      if (skill.isNotEmpty() && availableSkills.isNotEmpty() && skill !in availableSkills) {
        return ProfileApplyResult(
          false,
          messageDe = "Pre-Check fehlgeschlagen: Skill „$skill“ (Taste $btn) ist auf dieser Ente nicht verfügbar.",
        )
      }
    }

    if (!rpc.isConnected) {
      return ProfileApplyResult(false, messageDe = "Keine Verbindung zur Microduck.")
    }

    // 2. Backup
    val backupRes = readBindings(rpc)
    if (backupRes.isFailure) {
      return ProfileApplyResult(
        false,
        messageDe = "Backup der aktuellen Tastenbelegung fehlgeschlagen: ${backupRes.exceptionOrNull()?.message}",
      )
    }
    val backupMap = backupRes.getOrThrow().associate { it.button to it.skill }

    // 3. Apply
    for (btn in ControllerSpecCatalog.bindableLogicalKeys) {
      val desired = profile.bindings[btn] ?: ""
      val writeRes = bindButton(rpc, btn, desired, availableSkills)
      if (writeRes.isFailure) {
        rollbackBindings(rpc, backupMap)
        return ProfileApplyResult(
          ok = false,
          rolledBack = true,
          messageDe = "Fehler beim Schreiben von Taste „$btn“ – vorherige Belegung wurde automatisch wiederhergestellt.",
        )
      }
    }

    // 4. Read-back verification
    val verifiedRes = readBindings(rpc, availableSkills)
    if (verifiedRes.isFailure) {
      rollbackBindings(rpc, backupMap)
      return ProfileApplyResult(
        ok = false,
        rolledBack = true,
        messageDe = "Rücklesen nach Profilanwendung fehlgeschlagen – Rollback durchgeführt.",
      )
    }
    val verified = verifiedRes.getOrThrow()
    val mismatch = verified.firstOrNull { binding ->
      val expected = profile.bindings[binding.button] ?: ""
      binding.skill != expected
    }
    if (mismatch != null) {
      rollbackBindings(rpc, backupMap)
      return ProfileApplyResult(
        ok = false,
        rolledBack = true,
        verifiedBindings = verified,
        messageDe = "Verifizierung fehlgeschlagen bei Taste „${mismatch.button}“ (erwartet „${profile.bindings[mismatch.button]}“, erhalten „${mismatch.skill}“) – Rollback durchgeführt.",
      )
    }

    return ProfileApplyResult(
      ok = true,
      rolledBack = false,
      verifiedBindings = verified,
      messageDe = "Profil „${profile.name}“ erfolgreich angewendet und verifiziert.",
    )
  }

  private suspend fun rollbackBindings(rpc: RobotRpcClient, backup: Map<String, String>) {
    for ((btn, skill) in backup) {
      if (isBindableButton(btn)) {
        rpc.call("pad.bind", JSONObject().put("button", btn).put("skill", skill))
      }
    }
  }

  private fun loadCustomProfiles(duckId: String): List<ControllerProfile> {
    val raw = store.getString(DuckScopeKeys.scoped(duckId, "custom_profiles")) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val id = o.optString("id").trim()
          val name = o.optString("name").trim()
          val bObj = o.optJSONObject("bindings") ?: continue
          val map = linkedMapOf<String, String>()
          for (btn in ControllerSpecCatalog.bindableLogicalKeys) {
            map[btn] = bObj.optString(btn, "")
          }
          if (id.isNotEmpty() && name.isNotEmpty()) {
            add(ControllerProfile(id = id, name = name, bindings = map, isBuiltIn = false))
          }
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun persistCustomProfiles(duckId: String, profiles: List<ControllerProfile>) {
    val arr = JSONArray()
    for (p in profiles) {
      arr.put(
        JSONObject().apply {
          put("id", p.id)
          put("name", p.name)
          put("bindings", JSONObject(p.bindings))
        }
      )
    }
    store.putString(DuckScopeKeys.scoped(duckId, "custom_profiles"), arr.toString())
  }
}

// =================================================================================================
// 6. Visual Sequence Editor Store (No-Code Custom Trick Sequences)
// =================================================================================================

data class SequenceStep(
  val action: String,
  val labelDe: String,
  val durationMs: Int,
  val param: String? = null,
)

data class CustomTrickSequence(
  val id: String,
  val name: String,
  val steps: List<SequenceStep>,
  val repeatCount: Int = 1,
  val requiresAppConnection: Boolean = true,
) {
  val totalDurationMs: Int
    get() = steps.sumOf { it.durationMs } * repeatCount
}

class VisualSequenceEditorStore(
  private val store: KeyValueStore,
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_visual_sequences_v3"
    const val MAX_STEPS: Int = 12
    const val MAX_REPEATS: Int = 3
    const val MAX_TOTAL_DURATION_MS: Int = 20_000
    const val MIN_STEP_DURATION_MS: Int = 100

    val ALLOWED_STEP_ACTIONS: Set<String> = setOf(
      "look_left",
      "look_right",
      "look_up",
      "look_down",
      "look_center",
      "head_tilt",
      "nod",
      "shake_no",
      "quack",
      "chirp",
      "happy",
      "curious",
      "pause",
      "flashlight_on",
      "flashlight_off",
      "beak_open",
      "beak_close",
    )

    fun defaultProfessorTemplate(): CustomTrickSequence = CustomTrickSequence(
      id = "template_professor",
      name = "Professor",
      steps = listOf(
        SequenceStep("head_tilt", "Kopf nachdenklich neigen", 900),
        SequenceStep("look_left", "Links prüfen", 800),
        SequenceStep("look_right", "Rechts prüfen", 800),
        SequenceStep("nod", "Zustimmend nicken", 700),
        SequenceStep("chirp", "Weises Quaken", 500),
        SequenceStep("look_center", "Wieder geradeaus schauen", 600),
      ),
      repeatCount = 1,
      requiresAppConnection = true,
    )
  }

  fun validate(sequence: CustomTrickSequence): ValidationResult {
    val errors = mutableListOf<String>()
    if (sequence.name.trim().length < 2) {
      errors.add("Name des Ablaufs muss mindestens 2 Zeichen lang sein.")
    }
    if (sequence.steps.isEmpty()) {
      errors.add("Ein Ablauf muss mindestens einen Schritt enthalten.")
    }
    if (sequence.steps.size > MAX_STEPS) {
      errors.add("Ein Ablauf darf höchstens $MAX_STEPS Schritte enthalten (aktuell: ${sequence.steps.size}).")
    }
    if (sequence.repeatCount < 1 || sequence.repeatCount > MAX_REPEATS) {
      errors.add("Wiederholungen müssen zwischen 1 und $MAX_REPEATS liegen (aktuell: ${sequence.repeatCount}).")
    }
    var singlePassMs = 0L
    for ((idx, step) in sequence.steps.withIndex()) {
      if (step.action !in ALLOWED_STEP_ACTIONS) {
        errors.add("Schritt ${idx + 1}: Aktion „${step.action}“ ist nicht erlaubt.")
      }
      if (step.durationMs < MIN_STEP_DURATION_MS) {
        errors.add("Schritt ${idx + 1}: Dauer muss mindestens $MIN_STEP_DURATION_MS ms betragen.")
      }
      singlePassMs += step.durationMs.toLong().coerceAtLeast(0L)
    }
    val totalMs = singlePassMs * sequence.repeatCount.coerceAtLeast(1)
    if (totalMs > MAX_TOTAL_DURATION_MS) {
      errors.add("Gesamtdauer (${totalMs / 1000.0} s) überschreitet das Limit von ${MAX_TOTAL_DURATION_MS / 1000} s.")
    }
    return ValidationResult(errors.isEmpty(), errors)
  }

  fun listSequences(duckId: String): List<CustomTrickSequence> {
    val raw = store.getString(DuckScopeKeys.scoped(duckId, "sequences"))
    if (raw == null) return listOf(defaultProfessorTemplate())
    return try {
      val arr = JSONArray(raw)
      buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val stepsArr = o.optJSONArray("steps") ?: continue
          val steps = buildList(stepsArr.length()) {
            for (j in 0 until stepsArr.length()) {
              val s = stepsArr.optJSONObject(j) ?: continue
              add(
                SequenceStep(
                  action = s.optString("action"),
                  labelDe = s.optString("labelDe", s.optString("action")),
                  durationMs = s.optInt("durationMs", 500),
                  param = s.optString("param").takeIf { it.isNotBlank() },
                )
              )
            }
          }
          add(
            CustomTrickSequence(
              id = o.optString("id"),
              name = o.optString("name"),
              steps = steps,
              repeatCount = o.optInt("repeatCount", 1),
              requiresAppConnection = o.optBoolean("requiresAppConnection", true),
            )
          )
        }
      }
    } catch (_: Exception) {
      listOf(defaultProfessorTemplate())
    }
  }

  fun saveSequence(duckId: String, sequence: CustomTrickSequence): Result<CustomTrickSequence> {
    val res = validate(sequence)
    if (!res.ok) {
      return Result.failure(IllegalArgumentException(res.primaryMessageDe))
    }
    val cleanId = sequence.id.trim().ifEmpty { "seq_${UUID.randomUUID().toString().take(8)}" }
    val normalized = sequence.copy(id = cleanId, name = sequence.name.trim(), requiresAppConnection = true)
    val current = listSequences(duckId).filterNot { it.id == cleanId } + normalized
    persist(duckId, current)
    return Result.success(normalized)
  }

  fun deleteSequence(duckId: String, sequenceId: String): Boolean {
    val current = listSequences(duckId)
    val filtered = current.filterNot { it.id == sequenceId }
    if (filtered.size == current.size) return false
    persist(duckId, filtered)
    return true
  }

  private fun persist(duckId: String, sequences: List<CustomTrickSequence>) {
    val arr = JSONArray()
    for (seq in sequences) {
      val stepsArr = JSONArray()
      for (s in seq.steps) {
        stepsArr.put(
          JSONObject().apply {
            put("action", s.action)
            put("labelDe", s.labelDe)
            put("durationMs", s.durationMs)
            if (s.param != null) put("param", s.param)
          }
        )
      }
      arr.put(
        JSONObject().apply {
          put("id", seq.id)
          put("name", seq.name)
          put("steps", stepsArr)
          put("repeatCount", seq.repeatCount)
          put("requiresAppConnection", seq.requiresAppConnection)
        }
      )
    }
    store.putString(DuckScopeKeys.scoped(duckId, "sequences"), arr.toString())
  }
}
