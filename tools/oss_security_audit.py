#!/usr/bin/env python3
"""Automated Open-Source Security, Hygiene, and 5-Language i18n Parity Audit.

Usage:
    python tools/oss_security_audit.py --target .
    python tools/oss_security_audit.py --target dist/microduck-public-oss --strict-pii
    python tools/oss_security_audit.py --target . --i18n-only
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import subprocess
import sys
from typing import Dict, Iterable, List, Set, Tuple

REQUIRED_LANGUAGES: Tuple[str, ...] = ("de", "en", "fr", "es", "zh")
MAX_FILE_BYTES: int = 5 * 1024 * 1024  # 5 MB

REQUIRED_OSS_FILES: Tuple[str, ...] = (
    "LICENSE",
    "NOTICE",
    "README.md",
    "CONTRIBUTING.md",
    "CODE_OF_CONDUCT.md",
    "SECURITY.md",
    ".github/workflows/ci.yml",
    ".github/workflows/release.yml",
    ".github/ISSUE_TEMPLATE/bug_report.md",
    ".github/ISSUE_TEMPLATE/feature_request.md",
    ".github/ISSUE_TEMPLATE/config.yml",
    ".github/PULL_REQUEST_TEMPLATE.md",
)

FORBIDDEN_EXTENSIONS: Set[str] = {
    ".litertlm",
    ".sqlite3",
    ".sqlite",
    ".db",
    ".dpapi",
    ".mduck",
    ".keystore",
    ".jks",
    ".p12",
    ".pem",
    ".key",
    ".onnx",
}

FORBIDDEN_FILENAMES: Set[str] = {
    "local.properties",
    ".env",
}

FORBIDDEN_TOP_DIRS: Set[str] = {
    "private",
    "Referenz",
}

SKIP_DIRS: Set[str] = {
    ".git",
    ".gradle",
    ".kotlin",
    ".idea",
    ".venv",
    "__pycache__",
    "build",
    "target",
    "dist",
    "node_modules",
}

BINARY_EXTENSIONS: Set[str] = {
    ".png",
    ".jpg",
    ".jpeg",
    ".webp",
    ".gif",
    ".ico",
    ".jar",
    ".zip",
    ".tar",
    ".gz",
    ".exe",
    ".apk",
    ".aab",
    ".bin",
    ".so",
    ".dll",
    ".wav",
    ".pcm",
    ".mp3",
    ".mp4",
    ".ttf",
    ".otf",
    ".woff",
    ".woff2",
    ".pdf",
    ".pyc",
    ".pyo",
}

PLACEHOLDER_RE = re.compile(r"\{([a-zA-Z0-9_]+)\}")

SECRET_PATTERNS: Tuple[Tuple[str, re.Pattern[str]], ...] = (
    ("OpenAI/Anthropic-style API key", re.compile(r"\bsk-[A-Za-z0-9_-]{18,}\b")),
    ("Google API key", re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b")),
    ("GitHub classic PAT", re.compile(r"\bghp_[0-9A-Za-z]{36}\b")),
    ("GitHub fine-grained PAT", re.compile(r"\bgithub_pat_[0-9A-Za-z_]{20,}\b")),
    ("Hugging Face token", re.compile(r"\bhf_[0-9A-Za-z]{20,}\b")),
    ("Real md1: 64-hex setup code", re.compile(r"\bmd1:[0-9a-fA-F]{64}\b")),
    ("Private Figma document URL", re.compile(r"https?://(?:www\.)?figma\.com/(?:file|design|proto)/[A-Za-z0-9]+", re.I)),
    (
        "Local Windows user path",
        re.compile(r"[A-Za-z]:\\Users\\(?!\.\.\.|<[^>]+>|example|runner|ci|username|user\\)[A-Za-z0-9._-]+\\", re.I),
    ),
    (
        "Local POSIX home path",
        re.compile(r"/(?:Users|home)/(?!<[^>]+>|example|runner|ci|username|robot|pi|microduck)[a-zA-Z0-9._-]+/"),
    ),
    ("Local workstation drive path", re.compile(r"\b[E-Z]:\\(?:Projects|KI-)[^\s\"'`]*", re.I)),
)

STRICT_PII_PATTERNS: Tuple[Tuple[str, re.Pattern[str]], ...] = (
    ("Forbidden personal identifier (walter)", re.compile(r"\bwalter\b", re.I)),
    ("Forbidden private Android namespace", re.compile(r"de\.walter\.microduck", re.I)),
    ("Forbidden personal identifier (johanna)", re.compile(r"\bjohanna\b", re.I)),
    ("Forbidden personal duck name (takduck)", re.compile(r"\btakduck\b", re.I)),
    ("Forbidden personal duck ID (duck-12af)", re.compile(r"\bduck-12af\b", re.I)),
    ("Forbidden personal duck serial", re.compile(r"0a1c0093c30414ad", re.I)),
    ("Forbidden personal LAN subnet (192.168.68.x)", re.compile(r"192\.168\.68\.", re.I)),
    ("Forbidden personal hash/ID (68121fdd)", re.compile(r"68121fdd", re.I)),
    ("Forbidden personal server IP (188.245.x.x)", re.compile(r"188\.245\.", re.I)),
    ("Forbidden personal identifier (ilef)", re.compile(r"\bilef\b", re.I)),
    ("Forbidden personal identifier (feli)", re.compile(r"\bfeli\b", re.I)),
    ("Forbidden local path (F:\\KI-Studio)", re.compile(r"F:[\\/]+KI-Studio", re.I)),
    ("Forbidden local path (E:\\Projects\\Mikroduck)", re.compile(r"E:[\\/]+Projects[\\/]+Mikroduck", re.I)),
    ("Forbidden local path (D:\\Downloads)", re.compile(r"D:[\\/]+Downloads", re.I)),
)

STRICT_PII_SKIP_CONTENT_FILES: Set[str] = {
    "tools/oss_security_audit.py",
    "tools/export_public_oss.py",
}

SYNTHETIC_API_PREFIXES: Tuple[str, ...] = (
    "sk-test-",
    "sk-pixel-test-",
    "sk-ant-test-",
    "sk-fake-",
    "sk-dummy-",
    "sk-example-",
)


def is_synthetic_match(label: str, match_text: str) -> bool:
    lower = match_text.lower()
    if any(lower.startswith(prefix) for prefix in SYNTHETIC_API_PREFIXES):
        return True
    if "md1:" in lower:
        hex_part = lower.split("md1:", 1)[1]
        # Synthetic fixtures use repeating digits or ascending hex test patterns
        if len(set(hex_part)) <= 4:
            return True
        if hex_part.startswith("0123456789abcdef") or "deadbeef" in hex_part:
            return True
    return False


def get_git_tracked_files(target: pathlib.Path) -> Set[pathlib.Path] | None:
    if not (target / ".git").exists():
        return None
    try:
        proc = subprocess.run(
            ["git", "-C", str(target), "ls-files", "-z"],
            capture_output=True,
            check=True,
        )
    except Exception:
        return None
    raw = proc.stdout.decode("utf-8", errors="replace")
    return {target / rel for rel in raw.split("\0") if rel}


def iter_target_files(target: pathlib.Path, respect_gitignore: bool) -> Iterable[pathlib.Path]:
    tracked = get_git_tracked_files(target) if respect_gitignore else None
    if tracked is not None:
        for path in sorted(tracked):
            if path.is_file() and not any(part in SKIP_DIRS for part in path.relative_to(target).parts):
                yield path
        return

    for path in sorted(target.rglob("*")):
        rel_parts = path.relative_to(target).parts
        if any(part in SKIP_DIRS for part in rel_parts):
            continue
        if path.is_file():
            yield path


def audit_i18n(target: pathlib.Path) -> Tuple[List[str], Dict[str, int]]:
    errors: List[str] = []
    stats: Dict[str, int] = {}
    i18n_dir = target / "shared" / "i18n"

    if not i18n_dir.is_dir():
        return [f"Missing i18n directory: {i18n_dir}"], stats

    bundles: Dict[str, Dict[str, str]] = {}
    for lang in REQUIRED_LANGUAGES:
        bundle_path = i18n_dir / f"{lang}.json"
        if not bundle_path.is_file():
            errors.append(f"Missing i18n bundle: shared/i18n/{lang}.json")
            continue
        try:
            data = json.loads(bundle_path.read_text(encoding="utf-8"))
        except Exception as exc:
            errors.append(f"Invalid JSON in shared/i18n/{lang}.json: {exc}")
            continue
        if not isinstance(data, dict):
            errors.append(f"shared/i18n/{lang}.json must be a flat JSON object.")
            continue
        for key, value in data.items():
            if not isinstance(key, str) or not key.strip():
                errors.append(f"Invalid key in shared/i18n/{lang}.json: {key!r}")
            if not isinstance(value, str) or not value.strip():
                errors.append(f"Empty or non-string value for '{key}' in shared/i18n/{lang}.json")
        if data.get("meta.code") != lang:
            errors.append(f"shared/i18n/{lang}.json has meta.code={data.get('meta.code')!r}, expected {lang!r}")
        bundles[lang] = data
        stats[lang] = len(data)

    if len(bundles) == len(REQUIRED_LANGUAGES):
        ref_lang = "en"
        ref_keys = set(bundles[ref_lang].keys())
        for lang in REQUIRED_LANGUAGES:
            if lang == ref_lang:
                continue
            lang_keys = set(bundles[lang].keys())
            missing = sorted(ref_keys - lang_keys)
            extra = sorted(lang_keys - ref_keys)
            if missing:
                errors.append(f"shared/i18n/{lang}.json missing {len(missing)} keys vs en.json: {missing[:10]}")
            if extra:
                errors.append(f"shared/i18n/{lang}.json has {len(extra)} extra keys vs en.json: {extra[:10]}")

        for key in sorted(ref_keys):
            ref_placeholders = set(PLACEHOLDER_RE.findall(bundles[ref_lang][key]))
            for lang in REQUIRED_LANGUAGES:
                if key not in bundles[lang]:
                    continue
                lang_placeholders = set(PLACEHOLDER_RE.findall(bundles[lang][key]))
                if lang_placeholders != ref_placeholders:
                    errors.append(
                        f"Placeholder mismatch for '{key}' in {lang}.json: "
                        f"got {sorted(lang_placeholders)}, expected {sorted(ref_placeholders)}"
                    )

    help_path = i18n_dir / "help_and_troubleshooting.json"
    if not help_path.is_file():
        errors.append("Missing shared/i18n/help_and_troubleshooting.json")
    else:
        try:
            kb = json.loads(help_path.read_text(encoding="utf-8"))
        except Exception as exc:
            errors.append(f"Invalid JSON in shared/i18n/help_and_troubleshooting.json: {exc}")
            kb = None

        if isinstance(kb, dict):
            chapters = kb.get("chapters")
            troubleshooting = kb.get("troubleshooting")
            if not isinstance(chapters, list) or len(chapters) < 8:
                errors.append(
                    f"help_and_troubleshooting.json must define at least 8 chapters (found {len(chapters) if isinstance(chapters, list) else 'invalid'})"
                )
            else:
                stats["help_chapters"] = len(chapters)
                for idx, ch in enumerate(chapters):
                    cid = ch.get("id", f"index-{idx}") if isinstance(ch, dict) else f"index-{idx}"
                    for field in ("id", "icon", "action_target"):
                        if not isinstance(ch, dict) or not isinstance(ch.get(field), str) or not ch[field].strip():
                            errors.append(f"Chapter '{cid}' missing non-empty '{field}'")
                    for map_field in ("title", "summary"):
                        val = ch.get(map_field) if isinstance(ch, dict) else None
                        if not isinstance(val, dict):
                            errors.append(f"Chapter '{cid}' missing language map '{map_field}'")
                            continue
                        for lang in REQUIRED_LANGUAGES:
                            if not isinstance(val.get(lang), str) or not val[lang].strip():
                                errors.append(f"Chapter '{cid}' missing '{map_field}.{lang}'")
                    steps = ch.get("steps") if isinstance(ch, dict) else None
                    if not isinstance(steps, dict):
                        errors.append(f"Chapter '{cid}' missing language map 'steps'")
                    else:
                        for lang in REQUIRED_LANGUAGES:
                            items = steps.get(lang)
                            if not isinstance(items, list) or len(items) < 2 or not all(isinstance(s, str) and s.strip() for s in items):
                                errors.append(f"Chapter '{cid}' has invalid 'steps.{lang}'")

            if not isinstance(troubleshooting, list) or len(troubleshooting) < 7:
                errors.append(
                    f"help_and_troubleshooting.json must define at least 7 troubleshooting items (found {len(troubleshooting) if isinstance(troubleshooting, list) else 'invalid'})"
                )
            else:
                stats["help_troubleshooting"] = len(troubleshooting)
                for idx, card in enumerate(troubleshooting):
                    tid = card.get("id", f"index-{idx}") if isinstance(card, dict) else f"index-{idx}"
                    for field in ("id", "icon", "quick_action"):
                        if not isinstance(card, dict) or not isinstance(card.get(field), str) or not card[field].strip():
                            errors.append(f"Troubleshooting '{tid}' missing non-empty '{field}'")
                    for map_field in ("symptom", "causes"):
                        val = card.get(map_field) if isinstance(card, dict) else None
                        if not isinstance(val, dict):
                            errors.append(f"Troubleshooting '{tid}' missing language map '{map_field}'")
                            continue
                        for lang in REQUIRED_LANGUAGES:
                            if not isinstance(val.get(lang), str) or not val[lang].strip():
                                errors.append(f"Troubleshooting '{tid}' missing '{map_field}.{lang}'")
                    fixes = card.get("fixes") if isinstance(card, dict) else None
                    if not isinstance(fixes, dict):
                        errors.append(f"Troubleshooting '{tid}' missing language map 'fixes'")
                    else:
                        for lang in REQUIRED_LANGUAGES:
                            items = fixes.get(lang)
                            if not isinstance(items, list) or len(items) < 2 or not all(isinstance(s, str) and s.strip() for s in items):
                                errors.append(f"Troubleshooting '{tid}' has invalid 'fixes.{lang}'")
        elif kb is not None:
            errors.append("help_and_troubleshooting.json must be a JSON object.")

    return errors, stats


def audit_repository(target: pathlib.Path, respect_gitignore: bool, strict_pii: bool = False) -> List[str]:
    errors: List[str] = []

    # 1. Required OSS community files
    for rel in REQUIRED_OSS_FILES:
        if not (target / rel).is_file():
            errors.append(f"Missing required OSS file: {rel}")

    # 2. Forbidden top-level private directories (unless gitignore-respecting dev check)
    if not respect_gitignore:
        for forbidden_dir in FORBIDDEN_TOP_DIRS:
            if (target / forbidden_dir).exists():
                errors.append(f"Forbidden private directory present: {forbidden_dir}/")

        if strict_pii:
            for path in sorted(target.rglob("*")):
                rel_parts = path.relative_to(target).parts
                if any(part in SKIP_DIRS for part in rel_parts):
                    continue
                if path.is_dir():
                    rel_dir = path.relative_to(target).as_posix()
                    for label, pattern in STRICT_PII_PATTERNS:
                        if pattern.search(rel_dir):
                            errors.append(f"{label} detected in directory path: {rel_dir}/")

    # 3. Scan files for size limits, forbidden artifacts, and leaked secrets/PII
    for file_path in iter_target_files(target, respect_gitignore=respect_gitignore):
        rel = file_path.relative_to(target).as_posix()
        rel_parts = set(file_path.relative_to(target).parts)

        if any(d in rel_parts for d in FORBIDDEN_TOP_DIRS):
            errors.append(f"File inside forbidden directory: {rel}")
            continue

        if strict_pii:
            for label, pattern in STRICT_PII_PATTERNS:
                if pattern.search(rel):
                    errors.append(f"{label} detected in file path: {rel}")

        suffix = file_path.suffix.lower()
        if suffix in FORBIDDEN_EXTENSIONS or file_path.name in FORBIDDEN_FILENAMES or file_path.name.startswith(".env."):
            errors.append(f"Forbidden model/secret/database file present: {rel}")
            continue

        try:
            size = file_path.stat().st_size
        except OSError as exc:
            errors.append(f"Could not stat file {rel}: {exc}")
            continue

        if size > MAX_FILE_BYTES:
            errors.append(f"Oversized file (> 5 MB): {rel} ({size / (1024 * 1024):.2f} MB)")
            continue

        if suffix in BINARY_EXTENSIONS:
            continue

        # Skip scanning the audit script itself for regex definitions
        if rel in {"tools/oss_security_audit.py"}:
            continue

        try:
            text = file_path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        except OSError as exc:
            errors.append(f"Could not read {rel}: {exc}")
            continue

        for label, pattern in SECRET_PATTERNS:
            for match in pattern.finditer(text):
                snippet = match.group(0)
                if is_synthetic_match(label, snippet):
                    continue
                line_no = text.count("\n", 0, match.start()) + 1
                redacted = snippet[:12] + "..." if len(snippet) > 16 else snippet
                errors.append(f"{label} detected in {rel}:{line_no} ({redacted})")

        if strict_pii and rel not in STRICT_PII_SKIP_CONTENT_FILES:
            for label, pattern in STRICT_PII_PATTERNS:
                for match in pattern.finditer(text):
                    snippet = match.group(0)
                    line_no = text.count("\n", 0, match.start()) + 1
                    redacted = snippet[:12] + "..." if len(snippet) > 16 else snippet
                    errors.append(f"{label} detected in {rel}:{line_no} ({redacted})")

    return errors


def main(argv: List[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Microduck OSS Security, Hygiene & i18n Parity Audit")
    parser.add_argument("--target", default=".", help="Target repository directory to audit (default: .)")
    parser.add_argument("--i18n-only", action="store_true", help="Run only 5-language i18n and Help KB validation")
    parser.add_argument(
        "--respect-gitignore",
        action="store_true",
        help="Scan only git-tracked files (useful in a local dev workspace containing gitignored models/local.properties)",
    )
    parser.add_argument(
        "--strict-pii",
        action="store_true",
        help="Enable strict personal/private identifier & path scanning (used in public OSS exports and GitHub CI)",
    )
    args = parser.parse_args(argv)

    target = pathlib.Path(args.target).resolve()
    if not target.is_dir():
        print(f"ERROR: Target directory does not exist: {target}", file=sys.stderr)
        return 2

    i18n_errors, stats = audit_i18n(target)
    repo_errors = (
        []
        if args.i18n_only
        else audit_repository(target, respect_gitignore=args.respect_gitignore, strict_pii=args.strict_pii)
    )
    all_errors = i18n_errors + repo_errors

    print(f"=== Microduck OSS Security & i18n Audit: {target} ===")
    if stats:
        lang_summary = ", ".join(f"{lang}={stats.get(lang, 0)}" for lang in REQUIRED_LANGUAGES)
        print(
            f"i18n bundles: {lang_summary} | "
            f"help chapters={stats.get('help_chapters', 0)}, "
            f"troubleshooting={stats.get('help_troubleshooting', 0)}"
        )

    if all_errors:
        print(f"\nFAILED with {len(all_errors)} issue(s):")
        for err in all_errors:
            print(f"  - {err}")
        return 1

    print("PASSED: 0 security, hygiene, size, or 5-language i18n parity issues found.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
