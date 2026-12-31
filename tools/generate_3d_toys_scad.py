#!/usr/bin/env python3
"""Generate parametric, child/pet-safe OpenSCAD 3D toys for Bambu Lab A1 + AMS.

Creates 4 high-contrast, chamfered 45 mm base tokens designed for Microduck's
Speech-Play & offline visual object recognition module:
  - red_cube.scad
  - blue_cup.scad
  - yellow_star.scad
  - green_ring.scad

Each .scad file exposes a `part` selector ("all", "body", "symbol") so you can
either paint the embossed top symbol in Bambu Studio or export two aligned STL
bodies for effortless AMS multi-color printing.

Pure Python standard library (zero third-party dependencies).

Usage:
    python tools/generate_3d_toys_scad.py --out dist/3d-toys-scad
    python tools/generate_3d_toys_scad.py --out /tmp/toys --base-mm 45 --manifest
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
import textwrap
from typing import Dict, List

DEFAULT_BASE_MM = 45.0


def _header(title: str, toy_id: str, body_color: str, symbol_color: str, base_mm: float) -> str:
    return textwrap.dedent(
        f"""\
        // ============================================================================
        // Microduck Speech-Play 3D Toy: {title} ({toy_id})
        // Target printer: Bambu Lab A1 + AMS (0.4 mm nozzle, 0.20 mm layer, PLA Matte)
        // Safety geometry: {base_mm:.1f} mm base footprint, generous rounded chamfers,
        //                  no sharp corners or detachable small parts.
        // AMS workflow:    Set `part = "all"` for preview / single-mesh painting,
        //                  or export `part = "body"` and `part = "symbol"` separately.
        // Suggested PLA:   Body   = {body_color}
        //                  Symbol = {symbol_color}
        // ============================================================================

        $fn = 64;
        part = "all"; // "all" | "body" | "symbol"
        base_mm = {base_mm:.2f};
        symbol_relief = 1.60;
        """
    )


def build_red_cube_scad(base_mm: float) -> str:
    return _header(
        title="Red Cube",
        toy_id="red_cube",
        body_color="Bambu PLA Matte Scarlet Red (#DE4343)",
        symbol_color="Bambu PLA Matte Ivory White (#FFFFFF)",
        base_mm=base_mm,
    ) + textwrap.dedent(
        """\
        chamfer_r = 4.00;
        body_color = [0.87, 0.26, 0.26];
        symbol_color = [0.98, 0.98, 0.98];

        module rounded_cube_body(size, r) {
            inner = size - 2 * r;
            translate([0, 0, r])
            minkowski() {
                translate([-inner / 2, -inner / 2, 0])
                    cube([inner, inner, inner], center = false);
                sphere(r = r, $fn = 36);
            }
        }

        module cube_top_symbol(size, relief) {
            outer_sq = size * 0.54;
            inner_sq = size * 0.34;
            dot_r = size * 0.08;
            // Start 0.2 mm inside top face for clean AMS fusion
            translate([0, 0, size - 0.20]) {
                linear_extrude(height = relief + 0.20) {
                    difference() {
                        offset(r = 1.4)
                            square([outer_sq - 2.8, outer_sq - 2.8], center = true);
                        offset(r = 1.0)
                            square([inner_sq - 2.0, inner_sq - 2.0], center = true);
                    }
                    circle(r = dot_r);
                }
            }
        }

        if (part == "all" || part == "body") {
            color(body_color)
                rounded_cube_body(base_mm, chamfer_r);
        }
        if (part == "all" || part == "symbol") {
            color(symbol_color)
                cube_top_symbol(base_mm, symbol_relief);
        }
        """
    )


def build_blue_cup_scad(base_mm: float) -> str:
    return _header(
        title="Blue Cup",
        toy_id="blue_cup",
        body_color="Bambu PLA Matte Marine Blue (#0078BF)",
        symbol_color="Bambu PLA Matte Ivory White (#FFFFFF)",
        base_mm=base_mm,
    ) + textwrap.dedent(
        """\
        cup_height = base_mm * 1.02;
        bottom_r = base_mm / 2.0;
        top_r = (base_mm + 5.0) / 2.0;
        wall_t = 4.20;
        floor_t = 5.00;
        rim_r = wall_t / 2.0;
        body_color = [0.00, 0.47, 0.75];
        symbol_color = [0.98, 0.98, 0.98];

        module blue_cup_body() {
            union() {
                difference() {
                    // Tapered outer shell with chamfered bottom foot
                    union() {
                        cylinder(h = 2.5, r1 = bottom_r - 2.0, r2 = bottom_r);
                        translate([0, 0, 2.5])
                            cylinder(h = cup_height - 2.5 - rim_r, r1 = bottom_r, r2 = top_r);
                    }
                    // Smooth recessed cup cavity
                    translate([0, 0, floor_t])
                        cylinder(
                            h = cup_height - floor_t + 2.0,
                            r1 = bottom_r - wall_t,
                            r2 = top_r - wall_t
                        );
                }
                // Soft rounded drinking-safe lip around the rim
                translate([0, 0, cup_height - rim_r])
                    rotate_extrude(angle = 360)
                        translate([top_r - rim_r, 0, 0])
                            circle(r = rim_r);
            }
        }

        module droplet_2d(scale_mm) {
            union() {
                translate([0, -scale_mm * 0.18])
                    circle(r = scale_mm * 0.34);
                polygon(points = [
                    [0, scale_mm * 0.56],
                    [-scale_mm * 0.33, -scale_mm * 0.08],
                    [scale_mm * 0.33, -scale_mm * 0.08]
                ]);
            }
        }

        module blue_cup_symbol() {
            union() {
                // High-contrast AMS collar band near the upper rim
                translate([0, 0, cup_height - 8.5])
                    difference() {
                        cylinder(h = 3.2, r1 = top_r - 0.15, r2 = top_r + 0.55);
                        translate([0, 0, -0.5])
                            cylinder(h = 4.2, r = top_r - wall_t + 0.20);
                    }
                // Embossed droplet emblem centered on the inside floor (top-down camera cue)
                translate([0, 0, floor_t - 0.20])
                    linear_extrude(height = symbol_relief + 0.20)
                        offset(r = 0.8)
                            droplet_2d(base_mm * 0.38);
            }
        }

        if (part == "all" || part == "body") {
            color(body_color)
                blue_cup_body();
        }
        if (part == "all" || part == "symbol") {
            color(symbol_color)
                blue_cup_symbol();
        }
        """
    )


def build_yellow_star_scad(base_mm: float) -> str:
    return _header(
        title="Yellow Star",
        toy_id="yellow_star",
        body_color="Bambu PLA Matte Lemon Yellow (#F7D959)",
        symbol_color="Bambu PLA Matte Charcoal (#2B2B2B)",
        base_mm=base_mm,
    ) + textwrap.dedent(
        """\
        star_outer_r = (base_mm + 3.0) / 2.0;
        star_inner_r = base_mm * 0.28;
        star_height = 24.00;
        edge_r = 3.20;
        body_color = [0.97, 0.85, 0.35];
        symbol_color = [0.17, 0.17, 0.17];

        function star_points(n, r_out, r_in) = [
            for (i = [0 : 2 * n - 1])
                let(
                    a = i * 180 / n + 90,
                    r = (i % 2 == 0) ? r_out : r_in
                )
                [r * cos(a), r * sin(a)]
        ];

        module rounded_star_2d(r_out, r_in, corner_r) {
            offset(r = corner_r)
                offset(r = -corner_r)
                    polygon(points = star_points(5, r_out, r_in));
        }

        module yellow_star_body() {
            // Chamfered bottom + main body + chamfered top for child/pet-safe handling
            hull() {
                translate([0, 0, 0])
                    linear_extrude(height = 0.01)
                        offset(r = -2.2)
                            rounded_star_2d(star_outer_r, star_inner_r, edge_r);
                translate([0, 0, 2.4])
                    linear_extrude(height = star_height - 4.8)
                        rounded_star_2d(star_outer_r, star_inner_r, edge_r);
                translate([0, 0, star_height - 0.01])
                    linear_extrude(height = 0.01)
                        offset(r = -2.2)
                            rounded_star_2d(star_outer_r, star_inner_r, edge_r);
            }
        }

        module yellow_star_symbol() {
            translate([0, 0, star_height - 0.20])
                linear_extrude(height = symbol_relief + 0.20)
                    rounded_star_2d(star_outer_r * 0.56, star_inner_r * 0.56, 1.4);
        }

        if (part == "all" || part == "body") {
            color(body_color)
                yellow_star_body();
        }
        if (part == "all" || part == "symbol") {
            color(symbol_color)
                yellow_star_symbol();
        }
        """
    )


def build_green_ring_scad(base_mm: float) -> str:
    return _header(
        title="Green Ring",
        toy_id="green_ring",
        body_color="Bambu PLA Matte Grass Green (#61C680)",
        symbol_color="Bambu PLA Matte Ivory White (#FFFFFF)",
        base_mm=base_mm,
    ) + textwrap.dedent(
        """\
        outer_r = base_mm / 2.0;
        inner_r = base_mm * 0.235;
        ring_height = 20.00;
        bevel_r = 3.50;
        mid_r = (outer_r + inner_r) / 2.0;
        band_w = outer_r - inner_r;
        body_color = [0.38, 0.78, 0.50];
        symbol_color = [0.98, 0.98, 0.98];

        module ring_profile_2d() {
            // Flat bottom for rock-solid bed adhesion, generously rounded top & sides
            hull() {
                translate([inner_r + 1.8, 0])
                    square([band_w - 3.6, 1.2]);
                translate([inner_r + bevel_r, bevel_r])
                    circle(r = bevel_r);
                translate([outer_r - bevel_r, bevel_r])
                    circle(r = bevel_r);
                translate([inner_r + bevel_r, ring_height - bevel_r])
                    circle(r = bevel_r);
                translate([outer_r - bevel_r, ring_height - bevel_r])
                    circle(r = bevel_r);
            }
        }

        module green_ring_body() {
            rotate_extrude(angle = 360)
                ring_profile_2d();
        }

        module green_ring_symbol() {
            translate([0, 0, ring_height - 0.20]) {
                linear_extrude(height = symbol_relief + 0.20) {
                    // Continuous high-contrast circle ridge
                    difference() {
                        circle(r = mid_r + 1.35);
                        circle(r = mid_r - 1.35);
                    }
                    // Four cardinal alignment pips for robust orientation cues
                    for (deg = [0, 90, 180, 270]) {
                        rotate([0, 0, deg])
                            translate([mid_r, 0])
                                circle(r = 2.40);
                    }
                }
            }
        }

        if (part == "all" || part == "body") {
            color(body_color)
                green_ring_body();
        }
        if (part == "all" || part == "symbol") {
            color(symbol_color)
                green_ring_symbol();
        }
        """
    )


def generate_all(out_dir: pathlib.Path, base_mm: float = DEFAULT_BASE_MM, write_manifest: bool = False) -> List[pathlib.Path]:
    if base_mm < 35.0 or base_mm > 90.0:
        raise ValueError(f"base_mm must be between 35.0 and 90.0 mm for child/pet safety and build plate fit (got {base_mm}).")

    out_dir.mkdir(parents=True, exist_ok=True)

    generators: Dict[str, str] = {
        "red_cube.scad": build_red_cube_scad(base_mm),
        "blue_cup.scad": build_blue_cup_scad(base_mm),
        "yellow_star.scad": build_yellow_star_scad(base_mm),
        "green_ring.scad": build_green_ring_scad(base_mm),
    }

    written: List[pathlib.Path] = []
    for filename, content in generators.items():
        target = out_dir / filename
        target.write_text(content, encoding="utf-8", newline="\n")
        written.append(target)

    if write_manifest:
        manifest = {
            "generator": "tools/generate_3d_toys_scad.py",
            "target_printer": "Bambu Lab A1 + AMS",
            "recommended_filament": "PLA Matte (0.20 mm layer height, 0.4 mm nozzle)",
            "base_mm": round(base_mm, 2),
            "files": [p.name for p in written],
        }
        manifest_path = out_dir / "manifest.json"
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8", newline="\n")
        written.append(manifest_path)

    return written


def main(argv: List[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Generate 4 parametric OpenSCAD 3D toys for Microduck Speech-Play (Bambu Lab A1 + AMS)."
    )
    parser.add_argument(
        "--out",
        required=True,
        help="Output directory where the .scad files will be written.",
    )
    parser.add_argument(
        "--base-mm",
        type=float,
        default=DEFAULT_BASE_MM,
        help="Base footprint dimension in millimeters (default: 45.0, valid range: 35.0-90.0).",
    )
    parser.add_argument(
        "--manifest",
        action="store_true",
        help="Also write a manifest.json summary into the output directory.",
    )
    args = parser.parse_args(argv)

    try:
        files = generate_all(pathlib.Path(args.out).resolve(), base_mm=args.base_mm, write_manifest=args.manifest)
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(f"Generated {len(files)} file(s) in {pathlib.Path(args.out).resolve()}:")
    for path in files:
        print(f"  - {path.name} ({path.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
