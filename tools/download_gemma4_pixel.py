"""Resumable streaming downloader for official Gemma 4 LiteRT-LM models (with stall detection)."""
from __future__ import annotations

from pathlib import Path
import time
import urllib.request

DEST = Path(__file__).resolve().parent.parent / "private" / "pixel_models"
DEST.mkdir(parents=True, exist_ok=True)

MODELS = [
    (
        "gemma-4-E2B-it_Google_Tensor_G6.litertlm",
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G6.litertlm",
    ),
    (
        "gemma-4-E4B-it.litertlm",
        "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
    ),
]


def download_one(name: str, url: str) -> None:
    out = DEST / name
    # Probe total size
    req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "MicroduckDownloader/1.0"})
    with urllib.request.urlopen(req, timeout=20) as r:
        total = int(r.headers.get("Content-Length", "0"))
    print(f"[{name}] total={total / 1e9:.2f} GB, existing={out.stat().st_size / 1e9 if out.exists() else 0:.2f} GB", flush=True)

    for attempt in range(1, 12):
        existing = out.stat().st_size if out.exists() else 0
        if total > 0 and existing >= total:
            print(f"[{name}] COMPLETE ({existing / 1e9:.2f} GB)", flush=True)
            return
        headers = {"User-Agent": "MicroduckDownloader/1.0"}
        mode = "wb"
        if existing > 0:
            headers["Range"] = f"bytes={existing}-"
            mode = "ab"
        try:
            r_req = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(r_req, timeout=30) as resp, open(out, mode) as f:
                t_last = time.monotonic()
                bytes_since = 0
                while True:
                    chunk = resp.read(1024 * 1024)
                    if not chunk:
                        break
                    f.write(chunk)
                    existing += len(chunk)
                    bytes_since += len(chunk)
                    now = time.monotonic()
                    if now - t_last >= 5.0:
                        mbps = (bytes_since / 1e6) / (now - t_last)
                        pct = (100.0 * existing / total) if total else 0.0
                        print(f"[{name}] {existing / 1e9:.2f}/{total / 1e9:.2f} GB ({pct:.1f}%) @ {mbps:.1f} MB/s", flush=True)
                        t_last = now
                        bytes_since = 0
        except Exception as ex:
            print(f"[{name}] attempt {attempt} interrupted ({ex}); retrying in 2s...", flush=True)
            time.sleep(2)
    raise SystemExit(f"Download incomplete for {name}")


if __name__ == "__main__":
    for n, u in MODELS:
        download_one(n, u)
