"""Local 128-D multi-scale face-crop descriptor & privacy-strict person matcher (Windows).

Matches Android's FaceDescriptorCodec mathematically:
  - Input: 32x32x3 RGB face crop bytes (3072 bytes), decoded strictly in RAM.
  - Output: 128-D L2-normalized float vector.
  - Raw photos are NEVER written to disk, database, logs, or encrypted .mduck sync bundles.
"""
from __future__ import annotations

import base64
import math
from typing import Any

from .memory import cosine_similarity

PATCH_SIZE = 32
VECTOR_DIM = 128


def extract_face_descriptor_128d(
    rgb32: bytes | bytearray | list[int],
    landmark_ratios: list[float] | None = None,
) -> list[float]:
    if len(rgb32) != PATCH_SIZE * PATCH_SIZE * 3:
        raise ValueError(f"Erwartet {PATCH_SIZE * PATCH_SIZE * 3} RGB-Bytes, erhalten: {len(rgb32)}")

    n_px = PATCH_SIZE * PATCH_SIZE
    r_arr = [0.0] * n_px
    g_arr = [0.0] * n_px
    b_arr = [0.0] * n_px
    luma = [0.0] * n_px

    mean_luma = 0.0
    for i in range(n_px):
        r = rgb32[i * 3] / 255.0
        g = rgb32[i * 3 + 1] / 255.0
        b = rgb32[i * 3 + 2] / 255.0
        r_arr[i] = r
        g_arr[i] = g
        b_arr[i] = b
        y = 0.299 * r + 0.587 * g + 0.114 * b
        luma[i] = y
        mean_luma += y
    mean_luma /= n_px

    var_sum = sum((y - mean_luma) ** 2 for y in luma)
    std_luma = max(0.05, math.sqrt(var_sum / n_px))
    norm_luma = [(y - mean_luma) / std_luma for y in luma]

    feat: list[float] = []

    # 1) 64 dims: 8x8 mean normalized luminance blocks
    for by in range(8):
        for bx in range(8):
            s = 0.0
            for dy in range(4):
                row = (by * 4 + dy) * PATCH_SIZE + bx * 4
                s += norm_luma[row] + norm_luma[row + 1] + norm_luma[row + 2] + norm_luma[row + 3]
            feat.append((s / 16.0) * 0.85)

    # 2) 32 dims: 4x4 horizontal & vertical gradient energy
    for by in range(4):
        for bx in range(4):
            gx = 0.0
            gy = 0.0
            cnt = 0
            for dy in range(8):
                y = by * 8 + dy
                for dx in range(8):
                    x = bx * 8 + dx
                    if x + 1 < PATCH_SIZE and y + 1 < PATCH_SIZE:
                        c = norm_luma[y * PATCH_SIZE + x]
                        gx += abs(norm_luma[y * PATCH_SIZE + (x + 1)] - c)
                        gy += abs(norm_luma[(y + 1) * PATCH_SIZE + x] - c)
                        cnt += 1
            d = float(max(1, cnt))
            feat.append((gx / d) * 0.7)
            feat.append((gy / d) * 0.7)

    # 3) 24 dims: 8 facial zones (2 cols x 4 rows) normalized chrominance
    for zy in range(4):
        for zx in range(2):
            rg = 0.0
            byc = 0.0
            lm = 0.0
            cnt = 0
            for dy in range(8):
                y = zy * 8 + dy
                for dx in range(16):
                    x = zx * 16 + dx
                    idx = y * PATCH_SIZE + x
                    rg += r_arr[idx] - g_arr[idx]
                    byc += b_arr[idx] - 0.5 * (r_arr[idx] + g_arr[idx])
                    lm += luma[idx] - mean_luma
                    cnt += 1
            d = float(max(1, cnt))
            feat.append((rg / d) * 2.2)
            feat.append((byc / d) * 2.2)
            feat.append((lm / d) * 1.1)

    # 4) 8 dims: landmark geometry ratios (0 when not supplied)
    lr = landmark_ratios or []
    for i in range(8):
        feat.append((float(lr[i]) if i < len(lr) else 0.0) * 1.2)

    norm = math.sqrt(sum(v * v for v in feat))
    if norm > 1e-9:
        return [round(v / norm, 6) for v in feat]
    return feat


def extract_from_b64_rgb32(rgb32_b64: str) -> list[float]:
    raw = base64.b64decode(rgb32_b64)
    return extract_face_descriptor_128d(raw)


def match_face_128d(
    query: list[float],
    profiles: list[tuple[str, list[list[float]]]],
    enabled: bool,
    guest_mode: bool,
    threshold: float = 0.76,
    margin: float = 0.04,
) -> dict[str, Any]:
    if not enabled or guest_mode:
        return {"status": "disabled", "name": None, "score": 0.0, "detail": "Personenerkennung ist aus oder Gastmodus aktiv."}
    if not profiles:
        return {"status": "unknown", "name": None, "score": 0.0, "detail": "Noch keine vertrauten Personen eingelernt."}

    ranked: list[tuple[float, str]] = []
    for name, vecs in profiles:
        compat = [v for v in vecs if len(v) == len(query)]
        if not compat:
            continue
        scores = sorted((cosine_similarity(query, v) for v in compat), reverse=True)
        blended = (scores[0] * 0.7 + scores[1] * 0.3) if len(scores) >= 2 else scores[0]
        ranked.append((blended, name))

    ranked.sort(key=lambda x: x[0], reverse=True)
    if not ranked or ranked[0][0] < threshold:
        top = ranked[0][0] if ranked else 0.0
        return {
            "status": "unknown",
            "name": None,
            "score": round(top, 3),
            "detail": f"Unbekannte Person (höchste Ähnlichkeit {int(top * 100)} %, Schwelle {int(threshold * 100)} %).",
        }
    if len(ranked) >= 2 and (ranked[0][0] - ranked[1][0]) < margin:
        return {
            "status": "uncertain",
            "name": None,
            "score": round(ranked[0][0], 3),
            "detail": f"Unsicher zwischen {ranked[0][1]} ({int(ranked[0][0]*100)} %) und {ranked[1][1]} ({int(ranked[1][0]*100)} %).",
        }
    return {
        "status": "recognized",
        "name": ranked[0][1],
        "score": round(ranked[0][0], 3),
        "detail": f"Erkannt: {ranked[0][1]} ({int(ranked[0][0]*100)} % lokal, ohne Cloud).",
    }
