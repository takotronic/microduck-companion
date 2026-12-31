"""Neural 128-D Face Detection & Recognition (OpenCV Zoo YuNet + SFace via ONNX Runtime).

100% local, zero cloud, zero disk writes of raw photos:
  - Face Detector: face_detection_yunet_2023mar.onnx (0.22 MB) -> bbox + 5 landmarks
  - Alignment: 5-point Umeyama similarity transform to 112x112 ArcFace/SFace template
  - Identity Embedding: face_recognition_sface_2021dec.onnx (36.9 MB) -> 128-D L2-normalized vector

Matches Android's ML Kit 5-point alignment + SFace ONNX runtime mathematically so
enrolled household members get consistent, high-accuracy local recognition on Windows & Android.
"""
from __future__ import annotations

import io
import math
from pathlib import Path
from typing import Any

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

ort.set_default_logger_severity(3)

PROJECT_ROOT = Path(__file__).resolve().parent.parent.parent
DEFAULT_MODELS_DIR = PROJECT_ROOT / "private" / "face_models"
YUNET_FILENAME = "face_detection_yunet_2023mar.onnx"
SFACE_FILENAME = "face_recognition_sface_2021dec.onnx"

# Standard 112x112 ArcFace / OpenCV SFace 5-point landmark template:
# [left_eye (image left = subject's right), right_eye, nose, mouth_left, mouth_right]
ARCFACE_DST_112 = np.array(
    [
        [38.2946, 51.6963],
        [73.5318, 51.5014],
        [56.0252, 71.7366],
        [41.5493, 92.3655],
        [70.7299, 92.2041],
    ],
    dtype=np.float32,
)


def estimate_similarity_2x3(src: np.ndarray, dst: np.ndarray) -> np.ndarray:
    """Umeyama 2D similarity transform (scale + rotation + translation) from src(5,2) -> dst(5,2)."""
    src = np.asarray(src, dtype=np.float64)
    dst = np.asarray(dst, dtype=np.float64)
    num = src.shape[0]
    src_mean = src.mean(axis=0)
    dst_mean = dst.mean(axis=0)
    src_demean = src - src_mean
    dst_demean = dst - dst_mean

    cov = (dst_demean.T @ src_demean) / num
    u, s, vt = np.linalg.svd(cov)
    d = np.ones(2, dtype=np.float64)
    if np.linalg.det(cov) < 0:
        d[1] = -1.0
    rot = u @ np.diag(d) @ vt
    var_src = np.sum(src_demean ** 2) / num
    scale = (np.sum(s * d) / var_src) if var_src > 1e-12 else 1.0
    t = dst_mean - scale * (rot @ src_mean)
    m = np.zeros((2, 3), dtype=np.float64)
    m[:, :2] = scale * rot
    m[:, 2] = t
    return m


def warp_align_112(pil_rgb: Image.Image, landmarks_5: np.ndarray) -> Image.Image:
    """Warps PIL RGB image into aligned 112x112 face crop using exact inverse affine transform."""
    m = estimate_similarity_2x3(landmarks_5, ARCFACE_DST_112)
    # PIL Image.transform(AFFINE) expects inverse matrix (dst -> src): [a, b, c, d, e, f]
    a_mat = np.vstack([m, [0.0, 0.0, 1.0]])
    inv = np.linalg.inv(a_mat)
    coeffs = (inv[0, 0], inv[0, 1], inv[0, 2], inv[1, 0], inv[1, 1], inv[1, 2])
    return pil_rgb.transform((112, 112), Image.Transform.AFFINE, coeffs, resample=Image.Resampling.BILINEAR)


class NeuralFaceEngine:
    def __init__(self, models_dir: Path | str = DEFAULT_MODELS_DIR):
        self.models_dir = Path(models_dir)
        self.yunet_path = self.models_dir / YUNET_FILENAME
        self.sface_path = self.models_dir / SFACE_FILENAME
        self._yunet: ort.InferenceSession | None = None
        self._sface: ort.InferenceSession | None = None

    def is_available(self) -> bool:
        return self.yunet_path.is_file() and self.sface_path.is_file()

    def _ensure_loaded(self) -> None:
        if self._yunet is None:
            self._yunet = ort.InferenceSession(str(self.yunet_path), providers=["CPUExecutionProvider"])
        if self._sface is None:
            self._sface = ort.InferenceSession(str(self.sface_path), providers=["CPUExecutionProvider"])

    def detect_faces(self, pil_rgb: Image.Image, score_thresh: float = 0.55) -> list[dict[str, Any]]:
        self._ensure_loaded()
        assert self._yunet is not None
        orig_w, orig_h = pil_rgb.size
        # Letterbox preserve aspect ratio into 640x640
        scale = min(640.0 / orig_w, 640.0 / orig_h)
        new_w = max(1, int(round(orig_w * scale)))
        new_h = max(1, int(round(orig_h * scale)))
        resized = pil_rgb.resize((new_w, new_h), Image.Resampling.BILINEAR)
        canvas = Image.new("RGB", (640, 640), (0, 0, 0))
        canvas.paste(resized, (0, 0))
        rgb = np.asarray(canvas, dtype=np.float32)
        bgr = rgb[:, :, ::-1]  # YuNet expects BGR 0..255
        inp = np.transpose(bgr, (2, 0, 1))[None, :, :, :]

        out_names = [o.name for o in self._yunet.get_outputs()]
        outs = dict(zip(out_names, self._yunet.run(out_names, {"input": inp})))

        dets: list[dict[str, Any]] = []
        for stride in (8, 16, 32):
            cls = outs[f"cls_{stride}"][0, :, 0]
            obj = outs[f"obj_{stride}"][0, :, 0]
            bbox = outs[f"bbox_{stride}"][0]
            kps = outs[f"kps_{stride}"][0]
            scores = np.sqrt(np.clip(cls, 0.0, 1.0) * np.clip(obj, 0.0, 1.0))
            keep = np.where(scores >= score_thresh)[0]
            if keep.size == 0:
                continue
            grid_w = 640 // stride
            for idx in keep:
                gx = idx % grid_w
                gy = idx // grid_w
                cx = (gx + bbox[idx, 0]) * stride
                cy = (gy + bbox[idx, 1]) * stride
                bw = math.exp(float(bbox[idx, 2])) * stride
                bh = math.exp(float(bbox[idx, 3])) * stride
                x1 = (cx - bw / 2.0) / scale
                y1 = (cy - bh / 2.0) / scale
                w = bw / scale
                h = bh / scale
                lm = np.zeros((5, 2), dtype=np.float32)
                for k in range(5):
                    lm[k, 0] = ((gx + kps[idx, 2 * k]) * stride) / scale
                    lm[k, 1] = ((gy + kps[idx, 2 * k + 1]) * stride) / scale
                dets.append({
                    "score": float(scores[idx]),
                    "bbox": [float(x1), float(y1), float(w), float(h)],
                    "landmarks": lm,
                })

        # Simple NMS
        dets.sort(key=lambda d: d["score"], reverse=True)
        kept: list[dict[str, Any]] = []
        for d in dets:
            if all(self._iou(d["bbox"], k["bbox"]) < 0.35 for k in kept):
                kept.append(d)
        return kept

    @staticmethod
    def _iou(a: list[float], b: list[float]) -> float:
        ax1, ay1, aw, ah = a
        bx1, by1, bw, bh = b
        ix1 = max(ax1, bx1)
        iy1 = max(ay1, by1)
        ix2 = min(ax1 + aw, bx1 + bw)
        iy2 = min(ay1 + ah, by1 + bh)
        inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
        union = max(1e-6, aw * ah + bw * bh - inter)
        return inter / union

    def embed_aligned_112(self, aligned_rgb_112: Image.Image) -> list[float]:
        self._ensure_loaded()
        assert self._sface is not None
        rgb = np.asarray(aligned_rgb_112, dtype=np.float32)
        bgr = rgb[:, :, ::-1]  # SFace expects BGR 0..255 float32 NCHW
        inp = np.transpose(bgr, (2, 0, 1))[None, :, :, :]
        feat = self._sface.run(["fc1"], {"data": inp})[0][0]
        norm = float(np.linalg.norm(feat))
        if norm > 1e-9:
            feat = feat / norm
        return [round(float(x), 6) for x in feat]

    def extract_all_face_embeddings(self, image_bytes: bytes) -> dict[str, Any]:
        """Decodes image strictly in RAM, detects ALL faces, aligns 112x112, returns all 128-D SFace vectors."""
        img = ImageOps.exif_transpose(Image.open(io.BytesIO(image_bytes))).convert("RGB")
        try:
            dets = self.detect_faces(img)
            if not dets:
                return {"ok": False, "reason": "no_face", "faces": []}
            faces: list[dict[str, Any]] = []
            for d in dets:
                aligned = warp_align_112(img, d["landmarks"])
                try:
                    vec = self.embed_aligned_112(aligned)
                finally:
                    aligned.close()
                faces.append({
                    "score": round(d["score"], 4),
                    "area": float(d["bbox"][2] * d["bbox"][3]),
                    "vector": vec,
                })
            faces.sort(key=lambda f: f["area"], reverse=True)
            return {"ok": True, "faces_found": len(faces), "faces": faces}
        finally:
            img.close()

    def extract_primary_face_embedding(self, image_bytes: bytes) -> dict[str, Any]:
        """Decodes image strictly in RAM, detects largest face, aligns 112x112, returns 128-D SFace vector."""
        all_res = self.extract_all_face_embeddings(image_bytes)
        if not all_res["ok"]:
            return {"ok": False, "reason": "no_face"}
        best = all_res["faces"][0]
        return {
            "ok": True,
            "score": best["score"],
            "faces_found": all_res["faces_found"],
            "vector": best["vector"],
        }


def prune_enrollment_vectors(vectors: list[list[float]], min_consensus: float = 0.25) -> list[list[float]]:
    """Removes outlier faces (e.g. accidental second person in a group shot) during single-person enrollment."""
    if len(vectors) <= 2:
        return vectors
    mat = np.asarray(vectors, dtype=np.float64)
    mat = mat / np.maximum(np.linalg.norm(mat, axis=1, keepdims=True), 1e-9)
    sims = mat @ mat.T
    # Medoid = sample with highest median similarity to all other samples
    med_scores = np.median(sims, axis=1)
    medoid = mat[int(np.argmax(med_scores))]
    kept = [vectors[i] for i in range(len(vectors)) if float(mat[i] @ medoid) >= min_consensus]
    return kept if kept else vectors


def match_sface_128d(
    query: list[float],
    profiles: list[tuple[str, list[list[float]]]],
    enabled: bool = True,
    guest_mode: bool = False,
    threshold: float = 0.363,
    margin: float = 0.06,
) -> dict[str, Any]:
    """Official OpenCV SFace cosine matcher with threshold + inter-person margin."""
    if not enabled or guest_mode:
        return {"status": "disabled", "name": None, "score": 0.0, "detail": "Personenerkennung aus oder Gastmodus aktiv."}
    if not profiles:
        return {"status": "unknown", "name": None, "score": 0.0, "detail": "Noch keine vertrauten Personen eingelernt."}

    q = np.asarray(query, dtype=np.float64)
    qn = float(np.linalg.norm(q))
    if qn < 1e-9:
        return {"status": "unknown", "name": None, "score": 0.0, "detail": "Ungültiger Merkmalsvektor."}
    q = q / qn

    ranked: list[tuple[float, float, str]] = []
    for name, vecs in profiles:
        compat = [v for v in vecs if len(v) == len(query)]
        if not compat:
            continue
        mat = np.asarray(compat, dtype=np.float64)
        norms = np.linalg.norm(mat, axis=1, keepdims=True)
        mat = mat / np.maximum(norms, 1e-9)
        sims = np.sort(mat @ q)[::-1]
        # Centroid + top-k similarity blend for cross-angle & lighting robustness
        centroid = mat.mean(axis=0)
        centroid /= max(1e-9, float(np.linalg.norm(centroid)))
        c_sim = float(centroid @ q)
        top_k = float(sims[: min(3, len(sims))].mean())
        blended = 0.55 * top_k + 0.45 * c_sim
        ranked.append((blended, float(sims[0]), name))

    ranked.sort(key=lambda x: x[0], reverse=True)
    if not ranked or ranked[0][0] < threshold:
        top = ranked[0][0] if ranked else 0.0
        return {
            "status": "unknown",
            "name": None,
            "score": round(top, 3),
            "detail": f"Unbekannte Person (Ähnlichkeit {int(top * 100)} %, Schwelle {int(threshold * 100)} %).",
        }
    if len(ranked) >= 2 and (ranked[0][0] - ranked[1][0]) < margin:
        return {
            "status": "uncertain",
            "name": None,
            "score": round(ranked[0][0], 3),
            "detail": f"Unsicher zwischen {ranked[0][2]} ({int(ranked[0][0]*100)} %) und {ranked[1][2]} ({int(ranked[1][0]*100)} %).",
        }
    return {
        "status": "recognized",
        "name": ranked[0][2],
        "score": round(ranked[0][0], 3),
        "best_single": round(ranked[0][1], 3),
        "detail": f"Erkannt: {ranked[0][2]} ({int(ranked[0][0]*100)} % SFace-128D lokal, ohne Cloud).",
    }
