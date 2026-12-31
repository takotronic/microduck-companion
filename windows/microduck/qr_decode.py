"""In-RAM QR code decoder for Microduck setup codes (`md1:<robot_id>:<64hex>`).

Decodes uploaded photos or webcam snapshots strictly in RAM (never writes image files to disk)
using `cv2.QRCodeDetector` when `opencv-python-headless` is installed, with a graceful fallback
message when OpenCV is not installed.
"""
from __future__ import annotations

import base64
from typing import Any

from .pollen_noise import PollenSetupCodeParser

try:
    import cv2  # type: ignore
    import numpy as np  # type: ignore

    CV2_AVAILABLE = True
except Exception:  # pragma: no cover - optional runtime package
    cv2 = None  # type: ignore
    np = None  # type: ignore
    CV2_AVAILABLE = False


def decode_qr_image_b64(image_b64: str) -> dict[str, Any]:
    """Decode a Base64-encoded JPEG/PNG image strictly in RAM and validate as a Pollen setup code."""
    if not image_b64 or not isinstance(image_b64, str):
        return {
            "ok": False,
            "cv2_available": CV2_AVAILABLE,
            "reason": "empty_image",
            "message_de": "Kein Bild übermittelt. Bitte ein Foto wählen oder die Webcam nutzen.",
        }

    if not CV2_AVAILABLE:
        return {
            "ok": False,
            "cv2_available": False,
            "reason": "opencv_missing",
            "message_de": (
                "QR-Bilderkennung benötigt das optionale Paket 'opencv-python-headless' "
                "(pip install -r requirements.txt). Alternativ kannst du den Setup-Code (md1:...) direkt einfügen."
            ),
        }

    raw_b64 = image_b64.strip()
    if "," in raw_b64 and raw_b64.lower().startswith("data:"):
        raw_b64 = raw_b64.split(",", 1)[1]

    try:
        raw_bytes = base64.b64decode(raw_b64)
    except Exception:
        return {
            "ok": False,
            "cv2_available": True,
            "reason": "invalid_base64",
            "message_de": "Ungültige Base64-Bilddaten.",
        }

    arr = np.frombuffer(raw_bytes, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        return {
            "ok": False,
            "cv2_available": True,
            "reason": "decode_failed",
            "message_de": "Bildformat konnte nicht gelesen werden (JPEG oder PNG verwenden).",
        }

    detector = cv2.QRCodeDetector()
    decoded_text = ""
    candidates = [img]
    try:
        gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
        candidates.append(gray)
    except Exception:
        pass

    for frame in candidates:
        try:
            text, _, _ = detector.detectAndDecode(frame)
            if text and text.strip():
                decoded_text = text.strip()
                break
        except Exception:
            continue

    if not decoded_text:
        return {
            "ok": False,
            "cv2_available": True,
            "reason": "no_qr_found",
            "message_de": "Kein QR-Code im Bild erkannt. Bitte näher heranhalten und gut ausleuchten.",
        }

    parsed = PollenSetupCodeParser.parse(decoded_text)
    if parsed is None:
        return {
            "ok": False,
            "cv2_available": True,
            "reason": "invalid_setup_code",
            "message_de": (
                "QR-Code gelesen, aber kein gültiger Microduck-Setup-Code "
                "(erwartet: md1:<robot_id>:<64-Hex-Zeichen>)."
            ),
        }

    return {
        "ok": True,
        "cv2_available": True,
        "robot_id": parsed.robot_id,
        "canonical_code": parsed.canonical_code,
        "message_de": f"QR-Code erkannt: {parsed.robot_id} (Setup-Code gültig, im RAM geprüft).",
    }
