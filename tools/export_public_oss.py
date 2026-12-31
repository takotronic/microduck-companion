#!/usr/bin/env python3
"""Build a clean, standalone public Open-Source export of Microduck Companion.

Copies all open-source files into `dist/microduck-public-oss/`, excludes private
assets, personal dev logs, secrets, and build outputs, enforces public OSS
Android defaults (`org.microduck.companion` + safe `DIAGNOSTIC` startup),
initializes a fresh single-commit Git repository, and verifies 0 issues via
`tools/oss_security_audit.py`.

Usage:
    python tools/export_public_oss.py
    python tools/export_public_oss.py --out dist/microduck-public-oss
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import shutil
import stat
import subprocess
import sys
from typing import Set

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_EXPORT_DIR = REPO_ROOT / "dist" / "microduck-public-oss"

EXCLUDED_DIR_NAMES: Set[str] = {
    ".git",
    "dist",
    "private",
    "Referenz",
    "build",
    ".gradle",
    ".kotlin",
    "target",
    "__pycache__",
    ".venv",
    ".idea",
    "node_modules",
    "recordings",
    "captures",
    "local-models",
    "certs",
}

EXCLUDED_REL_PATHS: Set[str] = {
    "STATUS.md",
    "android/local.properties",
    "docs/Abnahme.md",
    "docs/Entwicklungsweg.md",
    "docs/Modellvergleich-und-DuFlex.md",
    "docs/Offline-Testkarte.md",
    "docs/Architektur.md",
    "docs/Bedienung-und-Fehlerhilfe.md",
    "docs/V3_1_HARDENING_AND_OSS_PLAN.md",
    "docs/V4_0_ROADMAP_AND_ARCHITECTURE.md",
    "tools/bin",
    "duck-audio-bridge-rs/duck-audio-bridge-aarch64",
    "android/app/src/main/assets/duck-audio-bridge-aarch64",
    "windows/microduck/assets/duck-audio-bridge-aarch64",
}

EXCLUDED_EXTENSIONS: Set[str] = {
    ".litertlm",
    ".task",
    ".onnx",
    ".gguf",
    ".safetensors",
    ".pt",
    ".pth",
    ".bin",
    ".exe",
    ".apk",
    ".aab",
    ".zip",
    ".tar",
    ".gz",
    ".wav",
    ".pcm",
    ".db",
    ".sqlite",
    ".sqlite3",
    ".dpapi",
    ".mduck",
    ".log",
    ".jks",
    ".keystore",
    ".p12",
    ".pem",
    ".key",
    ".crt",
    ".pyc",
    ".pyo",
    ".iml",
}

EXCLUDED_FILENAMES: Set[str] = {
    "local.properties",
    ".env",
    ".DS_Store",
    "Thumbs.db",
}


def _handle_remove_readonly(func, path, exc_info) -> None:
    try:
        os.chmod(path, stat.S_IWRITE)
        func(path)
    except Exception:
        raise exc_info[1]


def clean_directory(path: pathlib.Path) -> None:
    if path.exists():
        shutil.rmtree(path, onerror=_handle_remove_readonly)
    path.mkdir(parents=True, exist_ok=True)


def should_exclude(rel_posix: str, src_path: pathlib.Path) -> bool:
    if rel_posix in EXCLUDED_REL_PATHS:
        return True
    parts = rel_posix.split("/")
    if any(part in EXCLUDED_DIR_NAMES for part in parts):
        return True
    if any(rel_posix.startswith(prefix + "/") for prefix in EXCLUDED_REL_PATHS):
        return True
    if src_path.is_file():
        if src_path.name in EXCLUDED_FILENAMES or src_path.name.startswith(".env."):
            return True
        if src_path.suffix.lower() in EXCLUDED_EXTENSIONS:
            return True
    return False


def copy_clean_tree(src_root: pathlib.Path, dst_root: pathlib.Path) -> int:
    copied = 0
    for root_str, dirnames, filenames in os.walk(src_root):
        root_path = pathlib.Path(root_str)
        rel_dir = root_path.relative_to(src_root)

        # Prune excluded directories in-place so os.walk never descends into them
        kept_dirs = []
        for d in dirnames:
            child = root_path / d
            rel_posix = (rel_dir / d).as_posix() if rel_dir != pathlib.Path(".") else d
            if not should_exclude(rel_posix, child):
                kept_dirs.append(d)
        dirnames[:] = kept_dirs

        for fname in filenames:
            src_file = root_path / fname
            rel_posix = (rel_dir / fname).as_posix() if rel_dir != pathlib.Path(".") else fname
            if should_exclude(rel_posix, src_file):
                continue
            dst_file = dst_root / rel_posix
            dst_file.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src_file, dst_file)
            copied += 1
    return copied


PUBLIC_ANDROID_NAMESPACE = "org.microduck.companion"
PUBLIC_ANDROID_NS_PATH = "org/microduck/companion"


def _prune_empty_parents(start_dir: pathlib.Path, stop_at: pathlib.Path) -> None:
    current = start_dir
    stop_resolved = stop_at.resolve()
    while current.resolve() != stop_resolved:
        try:
            current.rmdir()
        except OSError:
            break
        current = current.parent


def sanitize_public_android_namespace(export_root: pathlib.Path) -> int:
    """Relocate local maintainer Android package tree to `org.microduck.companion` inside export_root only."""
    gradle_file = export_root / "android" / "app" / "build.gradle.kts"
    if not gradle_file.is_file():
        return 0

    gradle_text = gradle_file.read_text(encoding="utf-8")
    ns_match = re.search(r'^\s*namespace\s*=\s*"([^"]+)"', gradle_text, flags=re.MULTILINE)
    if not ns_match:
        return 0

    old_ns = ns_match.group(1).strip()
    if not old_ns or old_ns == PUBLIC_ANDROID_NAMESPACE:
        return 0

    old_rel_path = old_ns.replace(".", "/")
    old_parts = old_ns.split(".")
    new_parts = PUBLIC_ANDROID_NAMESPACE.split(".")

    # 1. Move Kotlin source trees under main / test / androidTest
    src_base = export_root / "android" / "app" / "src"
    for source_set in ("main", "test", "androidTest"):
        kotlin_root = src_base / source_set / "kotlin"
        old_dir = kotlin_root.joinpath(*old_parts)
        new_dir = kotlin_root.joinpath(*new_parts)
        if not old_dir.is_dir():
            continue
        new_dir.parent.mkdir(parents=True, exist_ok=True)
        if not new_dir.exists():
            shutil.move(str(old_dir), str(new_dir))
        else:
            for item in sorted(old_dir.rglob("*")):
                rel_item = item.relative_to(old_dir)
                target_item = new_dir / rel_item
                if item.is_dir():
                    target_item.mkdir(parents=True, exist_ok=True)
                else:
                    target_item.parent.mkdir(parents=True, exist_ok=True)
                    shutil.move(str(item), str(target_item))
            shutil.rmtree(old_dir, onerror=_handle_remove_readonly)
        _prune_empty_parents(old_dir.parent, kotlin_root)

    # 2. Rewrite package & path references across Android sources, docs, and CHANGELOG.md
    android_exts = {".kt", ".kts", ".xml", ".pro"}
    rewritten = 0

    def rewrite_file(path: pathlib.Path) -> None:
        nonlocal rewritten
        if not path.is_file():
            return
        try:
            content = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            return
        updated = content.replace(old_ns, PUBLIC_ANDROID_NAMESPACE).replace(old_rel_path, PUBLIC_ANDROID_NS_PATH)
        if updated != content:
            path.write_text(updated, encoding="utf-8")
            rewritten += 1

    android_dir = export_root / "android"
    if android_dir.is_dir():
        for file_path in sorted(android_dir.rglob("*")):
            if file_path.is_file() and file_path.suffix.lower() in android_exts:
                rewrite_file(file_path)

    docs_dir = export_root / "docs"
    if docs_dir.is_dir():
        for file_path in sorted(docs_dir.rglob("*.md")):
            rewrite_file(file_path)

    for top_doc in ("CHANGELOG.md", "README.md"):
        rewrite_file(export_root / top_doc)

    return rewritten


def enforce_public_android_defaults(export_root: pathlib.Path) -> None:
    gradle_file = export_root / "android" / "app" / "build.gradle.kts"
    if not gradle_file.is_file():
        raise FileNotFoundError(f"Expected Gradle config at {gradle_file}")

    text = gradle_file.read_text(encoding="utf-8")
    updated = text

    # Ensure public default applicationId and namespace are org.microduck.companion
    updated = re.sub(
        r'resolveEditionProp\("microduck\.applicationId",\s*"[^"]+"\)',
        f'resolveEditionProp("microduck.applicationId", "{PUBLIC_ANDROID_NAMESPACE}")',
        updated,
    )
    updated = re.sub(
        r'applicationId\s*=\s*"[^"]+"',
        f'applicationId = "{PUBLIC_ANDROID_NAMESPACE}"',
        updated,
    )
    updated = re.sub(
        r'namespace\s*=\s*"[^"]+"',
        f'namespace = "{PUBLIC_ANDROID_NAMESPACE}"',
        updated,
    )

    # Ensure safe DIAGNOSTIC default (walk mode disabled by default)
    updated = re.sub(
        r'resolveEditionProp\("microduck\.defaultWalkMode",\s*"[^"]+"\)',
        'resolveEditionProp("microduck.defaultWalkMode", "false")',
        updated,
    )

    if updated != text:
        gradle_file.write_text(updated, encoding="utf-8")

    # Double-check required defaults are present
    final_text = gradle_file.read_text(encoding="utf-8")
    if PUBLIC_ANDROID_NAMESPACE not in final_text:
        raise RuntimeError(f"Public export Gradle config does not default to {PUBLIC_ANDROID_NAMESPACE}!")
    if (export_root / "android" / "local.properties").exists():
        raise RuntimeError("android/local.properties must never exist in public export!")


def init_clean_git_repo(export_root: pathlib.Path) -> None:
    def run_git(*args: str) -> None:
        subprocess.run(
            ["git", "-C", str(export_root), *args],
            check=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )

    run_git("init", "-b", "main")
    run_git("config", "user.name", "Microduck Contributors")
    run_git("config", "user.email", "contributors@microduck.invalid")
    run_git("add", "-A")
    # Preserve POSIX executable bits when exporting from Windows
    for exe_rel in (
        "android/gradlew",
        "duck-audio-bridge/install.sh",
        "duck-audio-bridge/uninstall.sh",
    ):
        if (export_root / exe_rel).is_file():
            run_git("update-index", "--chmod=+x", exe_rel)
    run_git("commit", "-m", "chore: initial public open-source release v4.2.0")


def run_security_audit(export_root: pathlib.Path) -> int:
    tools_dir = str(pathlib.Path(__file__).resolve().parent)
    if tools_dir not in sys.path:
        sys.path.insert(0, tools_dir)
    import oss_security_audit

    return int(oss_security_audit.main(["--target", str(export_root), "--strict-pii"]))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Export clean public OSS repository for Microduck Companion")
    parser.add_argument(
        "--out",
        default=str(DEFAULT_EXPORT_DIR),
        help=f"Output directory for clean public export (default: {DEFAULT_EXPORT_DIR})",
    )
    parser.add_argument(
        "--skip-git",
        action="store_true",
        help="Skip initializing a fresh single-commit Git repo in the export directory",
    )
    args = parser.parse_args(argv)

    export_root = pathlib.Path(args.out).resolve()
    print(f"Exporting clean public OSS snapshot to: {export_root}")

    clean_directory(export_root)
    count = copy_clean_tree(REPO_ROOT, export_root)
    print(f"Copied {count} clean open-source files.")

    rewritten = sanitize_public_android_namespace(export_root)
    print(f"Sanitized public Android namespace ({PUBLIC_ANDROID_NAMESPACE}) across {rewritten} file(s).")

    enforce_public_android_defaults(export_root)
    print(f"Verified public Android defaults ({PUBLIC_ANDROID_NAMESPACE} + safe DIAGNOSTIC mode).")

    if not args.skip_git:
        init_clean_git_repo(export_root)
        print("Initialized fresh single-commit Git repository on branch 'main'.")

    rc = run_security_audit(export_root)
    if rc != 0:
        print("ERROR: Public OSS security audit FAILED! Do not publish this export.", file=sys.stderr)
        return rc

    print(f"\nSUCCESS: Clean public OSS export ready at {export_root}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
