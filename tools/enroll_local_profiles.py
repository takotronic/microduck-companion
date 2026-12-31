"""Local RAM-only face enrollment tool (YuNet + SFace 128-D) for Microduck Windows & Pixel.

Reads photos directly from a ZIP archive or folder strictly in RAM (never writes raw
photos to disk), extracts clean single-face SFace 128-D identity embeddings, runs
Leave-One-Out verification, and stores ONLY numeric embeddings in local SQLite.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import sys
import zipfile

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "windows"))

from microduck.memory import MemoryStore
from microduck.neural_face import NeuralFaceEngine, match_sface_128d, prune_enrollment_vectors
from microduck.safety import normalize_text


def extract_from_zip(engine: NeuralFaceEngine, zip_path: Path) -> tuple[list[list[float]], list[list[list[float]]]]:
    single_vecs: list[list[float]] = []
    all_photo_faces: list[list[list[float]]] = []
    with zipfile.ZipFile(zip_path) as z:
        imgs = sorted(
            [i for i in z.infolist() if not i.is_dir() and i.filename.lower().endswith((".jpg", ".jpeg", ".png", ".webp"))],
            key=lambda x: x.filename,
        )
        for info in imgs:
            res = engine.extract_all_face_embeddings(z.read(info.filename))
            if not res["ok"]:
                continue
            vecs = [f["vector"] for f in res["faces"]]
            all_photo_faces.append(vecs)
            if len(vecs) == 1:
                single_vecs.append(vecs[0])
    pruned = prune_enrollment_vectors(single_vecs)
    return pruned, all_photo_faces


def main() -> int:
    ap = argparse.ArgumentParser(description="RAM-only local SFace enrollment for Microduck")
    ap.add_argument("--person", action="append", required=True, help="Name=PathToZip (repeatable)")
    ap.add_argument("--db", default=str(ROOT / "private" / "windows_data" / "microduck.sqlite3"))
    ap.add_argument("--consent", action="store_true", help="Explicit user consent confirmation")
    ap.add_argument("--export-local-json", default="", help="Optional private temp JSON path for direct local device push")
    args = ap.parse_args()
    if not args.consent:
        raise SystemExit("Abbruch: --consent erforderlich.")

    engine = NeuralFaceEngine()
    if not engine.is_available():
        raise SystemExit("Fehler: YuNet/SFace ONNX-Modelle fehlen unter private/face_models/.")

    store = MemoryStore(args.db, embedding_model_version="sface-128d-v1")
    profiles: dict[str, list[list[float]]] = {}
    all_photos: list[tuple[str, list[list[float]]]] = []

    for spec in args.person:
        name, zstr = spec.split("=", 1)
        clean = name.strip()
        vecs, photo_faces = extract_from_zip(engine, Path(zstr.strip()))
        profiles[clean] = vecs
        for pf in photo_faces:
            all_photos.append((clean, pf))
        pid = f"person-{normalize_text(clean).replace(' ', '-')}"
        store.register_person(pid, clean, True, vecs)
        print(f"Eingelernt (nur lokal SQLite): {clean} -> {len(vecs)} saubere SFace-128D-Vektoren")

    # Verify Leave-One-Out across every single photo (single-face + group photos)
    hits = 0
    for true_name, face_vecs in all_photos:
        test_profiles = []
        for pname, pvecs in profiles.items():
            if pname == true_name and len(face_vecs) == 1:
                use = [v for v in pvecs if v != face_vecs[0]]
            else:
                use = pvecs
            test_profiles.append((pname, use))
        preds = [match_sface_128d(v, test_profiles)["name"] for v in face_vecs]
        if true_name in preds:
            hits += 1
    print(f"Leave-One-Out Verifikation über alle {len(all_photos)} Fotos: {hits}/{len(all_photos)} ({100.0*hits/max(1,len(all_photos)):.1f} %)")

    if args.export_local_json:
        Path(args.export_local_json).write_text(
            json.dumps(
                [
                    {
                        "id": f"person-{normalize_text(k).replace(' ', '-')}",
                        "display_name": k,
                        "model_version": "sface-128d-v1",
                        "vectors": v,
                    }
                    for k, v in profiles.items()
                ]
            ),
            encoding="utf-8",
        )
    store.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
