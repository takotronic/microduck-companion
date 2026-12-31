# 3D-Printable Toys & Speech-Play Pack (`v4.0.0`)

Microduck `v4.0.0` introduces an optional, open-source **Speech-Play & 3D Toys Pack** combining four tactile, camera-friendly 3D-printable tokens with five-language playful voice activities (`DE` · `EN` · `FR` · `ES` · `ZH`).

> **Important Disclaimer:** This is an **experimental playful communication and 3D-toy module**. It is **NOT** a certified medical, diagnostic, or therapeutic device, and it does not replace professional speech therapy or clinical advice. Always supervise young children and pets around 3D-printed objects and moving robots.

---

## 1. The 4 Printable Tokens (`45 mm` Base)

All four models are generated from pure Python via [`tools/generate_3d_toys_scad.py`](../tools/generate_3d_toys_scad.py) and described in [`shared/contract/speech_play_pack.json`](../shared/contract/speech_play_pack.json):

| Token ID | Shape & Dimensions | Embossed Top Symbol | AMS Slot 1 (Body) | AMS Slot 2 (Symbol) |
| --- | --- | --- | --- | --- |
| `red_cube` | 45 × 45 × 45 mm rounded cube (4 mm chamfer) | Hollow square + center dot | Bambu PLA Matte Scarlet Red (`#DE4343`) | Bambu PLA Matte Ivory White (`#FFFFFF`) |
| `blue_cup` | 45 mm base, 50 mm rim, 46 mm tall, 4.2 mm wall | Upper contrast band + inner droplet | Bambu PLA Matte Marine Blue (`#0078BF`) | Bambu PLA Matte Ivory White (`#FFFFFF`) |
| `yellow_star` | 48 mm outer Ø, 24 mm tall rounded 5-point star | Centered 5-point star | Bambu PLA Matte Lemon Yellow (`#F7D959`) | Bambu PLA Matte Charcoal (`#2B2B2B`) |
| `green_ring` | 45 mm outer Ø, 21 mm inner Ø, 20 mm tall | Circular ridge + 4 cardinal pips | Bambu PLA Matte Grass Green (`#61C680`) | Bambu PLA Matte Ivory White (`#FFFFFF`) |

---

## 2. Generating the OpenSCAD Files

Run the stdlib generator script (no extra Python packages required):

```bash
python tools/generate_3d_toys_scad.py --out dist/3d-toys-scad --manifest
```

This writes `red_cube.scad`, `blue_cup.scad`, `yellow_star.scad`, `green_ring.scad`, and `manifest.json` into `dist/3d-toys-scad/`.

### Exporting Multi-Color Meshes for Bambu Studio + AMS

Each `.scad` file provides a `part` variable (`"all"`, `"body"`, or `"symbol"`):

- **Option A — Two-Mesh AMS Assembly (Crispest Color Boundary):**
  1. Open a `.scad` file in [OpenSCAD](https://openscad.org/), set `part = "body";`, render (`F6`), and export `*_body.stl`.
  2. Set `part = "symbol";`, render (`F6`), and export `*_symbol.stl`.
  3. Select **both** STLs together and drag them onto the Bambu Studio build plate; click **Yes** when asked *"Load these files as a single object with multiple parts?"*.
  4. Assign Slot 1 (body color) and Slot 2 (high-contrast symbol color) in the **Objects** list.
- **Option B — Single-Mesh Painting:**
  - Export with `part = "all";` and use Bambu Studio's **Color Painting → Height Range / Smart Fill** tool on the 1.6 mm raised top symbol.

---

## 3. Slicing Guide for Bambu Lab A1 + AMS

### Why **PLA Matte** Matters for Computer Vision
Glossy or silk filaments reflect overhead LEDs and windows as bright white specular highlights, which washes out saturation (`S`) and throws off offline HSV and visual object recognition. **Matte PLA** diffuses room light evenly so Microduck's camera sees clean, repeatable colors at any angle.

### Recommended Bambu Studio Settings

| Parameter | Recommended Value | Why |
| --- | --- | --- |
| **Printer / Plate** | Bambu Lab A1 + Textured PEI Plate (65 °C) | Clean bottom texture, zero warping |
| **Nozzle** | 0.4 mm Stainless / Hardened | Fast, crisp 1.6 mm symbol relief |
| **Layer Height** | **0.20 mm Standard** | Smooth chamfers without long print times |
| **Wall Loops** | 3 walls (1.2 mm+) | Durable against drops and gentle beak grabs |
| **Infill** | 15% Gyroid | Lightweight yet sturdy and balanced |
| **Supports** | **None needed** | All overhangs and chamfers are self-supporting |
| **AMS Prime Tower** | Enabled (default) | Ensures razor-sharp contrast on the top symbol |
| **Filament Order** | Load Matte Red, Blue, Yellow, Green + White/Charcoal | Print all 4 bodies in one or two plates with minimal swaps |

### Physical Safety Checklist
1. Keep `--base-mm` at **45.0 mm** (never shrink below 35 mm) so every token stays well above small-part safety thresholds.
2. Inspect freshly printed pieces for stray filament strings or rough brim remnants before play.
3. Because the embossed symbol is fused directly into the body (`0.20 mm` overlap in OpenSCAD), there are no glued or snap-fit small parts that can detach.

---

## 4. How the Modular Speech-Play Pack Works

All activity definitions, 5-language prompts, toy HSV calibration ranges, and robot reaction hooks live in one declarative contract:

- [`shared/contract/speech_play_pack.json`](../shared/contract/speech_play_pack.json)

### Built-In Activities (All Safe in `Head Only` / `Rest` Modes)
Every activity sets `"walk_required": false`, so the robot never activates leg locomotion during tabletop speech-play sessions:

1. **`vocab_explorer` (Vocabulary Explorer):** Show a 3D toy, name its color and shape together, and brainstorm matching everyday words.
2. **`verbal_instructions` (Follow the Instruction):** Clear one- and two-step spatial prompts (*next to*, *on top of*, *to the left*, *in front of*).
3. **`story_starter` (Story Starter):** Collaborative mini-story prompts turning the cube, cup, star, and ring into playful props.
4. **`memory_3d` (3D Toy Memory):** Sequence and "what's missing?" rounds using 3–4 tokens on the table.

### Safe Robot Reaction Hooks
Activities map game moments (`on_start`, `on_prompt`, `on_match`, `on_praise`) exclusively to bounded, non-locomotion reactions:
- `nod` — gentle affirmative head nod
- `happy` — cheerful expression + soft quack
- `head_tilt` — curious head roll
- `chirp` — short friendly duck chirp

---

## 5. Extending the Pack (Contributor Guide)

Contributors can add new 3D toys or playful activities without changing core Android/Windows code:

1. **Add a new toy entry** under `printable_toys` in `shared/contract/speech_play_pack.json` with:
   - `id`, `scad_file`, `dimensions_mm`, `ams_filaments`, `hsv_detection` (OpenCV `H: 0–179`, `S/V: 0–255`), `embossed_symbol`, and 5-language `names` (`de`, `en`, `fr`, `es`, `zh`).
   - Optionally add a matching generator function to `tools/generate_3d_toys_scad.py`.
2. **Add a new activity** under `activities` with:
   - `id`, `walk_required: false`, `recommended_toys`, 5-language `title` and `description`, 4 prompts per language under `prompts`, and `robot_reactions` limited to `{nod, happy, head_tilt, chirp}`.
3. **Add matching i18n keys** across all 5 files in `shared/i18n/{de,en,fr,es,zh}.json`.
4. **Verify parity & security:**
   ```bash
   python tools/oss_security_audit.py --target . --respect-gitignore
   ```
