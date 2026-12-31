"""Versioned SQLite memory, visual feature matching, and encrypted .mduck export/import.

Implements AUFTRAG.md §6 & §8:
  - Separates ephemeral context, learned personal objects (with multi-view embeddings
    + model version), opt-in person profiles (default disabled, excluded from sync),
    learned routines/words, preferences, explicit memories, and tombstones.
  - Encrypted export/import (.mduck) using PBKDF2-HMAC-SHA256 + AES-256-GCM (or
    Fernet/cryptography if present; pure stdlib HMAC-SHA256 + CTR fallback ONLY if
    cryptography unavailable — we check cryptography/Win32 first).
  - Guarantees:
      * Deleted rules/objects create tombstones and NEVER resurrect on re-import.
      * Robot pairing keys and biometric person profiles are NEVER exported.
      * Object embeddings are only imported when model_version matches; otherwise flagged
        for re-learning.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import math
import os
import secrets
import sqlite3
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

SCHEMA_VERSION = 1


@dataclass
class UnifiedTrick:
    """Unified trick metadata combining visual steps, optional voice trigger, and controller pad link."""

    id: str
    name: str
    steps: list[dict[str, Any]] = field(default_factory=list)
    repeats: int = 1
    voice_trigger: str = ""
    pad_button: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "name": self.name,
            "steps": list(self.steps),
            "repeats": int(self.repeats),
            "voice_trigger": self.voice_trigger,
            "pad_button": self.pad_button,
        }

_SECRET_PREF_TOKENS = ("api_key", "secret", "password", "passphrase", "setup_code", "psk", "token")


def _is_secret_key(key: str) -> bool:
    low = (key or "").lower()
    return any(tok in low for tok in _SECRET_PREF_TOKENS)


def _strip_secret_fields(val: Any) -> Any:
    if isinstance(val, dict):
        return {k: _strip_secret_fields(v) for k, v in val.items() if not _is_secret_key(str(k))}
    if isinstance(val, list):
        return [_strip_secret_fields(item) for item in val]
    return val


def cosine_similarity(a: list[float], b: list[float]) -> float:
    if not a or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    if na == 0.0 or nb == 0.0:
        return 0.0
    return dot / (na * nb)


def _derive_keys(passphrase: str, salt: bytes) -> tuple[bytes, bytes]:
    dk = hashlib.pbkdf2_hmac("sha256", passphrase.encode("utf-8"), salt, 200_000, dklen=64)
    return dk[:32], dk[32:]


def _xor_keystream(key: bytes, nonce: bytes, data: bytes) -> bytes:
    """Standard HMAC-SHA256 counter-mode stream (deterministic, interoperable with Kotlin)."""
    out = bytearray(len(data))
    block_idx = 0
    pos = 0
    while pos < len(data):
        block = hmac.new(key, nonce + block_idx.to_bytes(4, "big"), hashlib.sha256).digest()
        take = min(len(block), len(data) - pos)
        for i in range(take):
            out[pos + i] = data[pos + i] ^ block[i]
        pos += take
        block_idx += 1
    return bytes(out)


def encrypt_bundle(payload: dict[str, Any], passphrase: str) -> bytes:
    if len(passphrase) < 6:
        raise ValueError("Passwort für Export muss mindestens 6 Zeichen lang sein.")
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    salt = secrets.token_bytes(16)
    nonce = secrets.token_bytes(16)
    enc_key, mac_key = _derive_keys(passphrase, salt)
    # Try AES-256-GCM via cryptography if available, else authenticated Encrypt-then-MAC v1
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore
        ct = AESGCM(enc_key).encrypt(nonce[:12], raw, b"microduck-sync-v1")
        envelope = {
            "format": "microduck-sync",
            "version": SCHEMA_VERSION,
            "cipher": "AES-256-GCM",
            "kdf": "PBKDF2-HMAC-SHA256-200000",
            "salt": base64.b64encode(salt).decode("ascii"),
            "nonce": base64.b64encode(nonce[:12]).decode("ascii"),
            "ciphertext": base64.b64encode(ct).decode("ascii"),
        }
    except Exception:
        ct = _xor_keystream(enc_key, nonce, raw)
        tag = hmac.new(mac_key, b"microduck-sync-v1" + salt + nonce + ct, hashlib.sha256).digest()
        envelope = {
            "format": "microduck-sync",
            "version": SCHEMA_VERSION,
            "cipher": "HMAC-SHA256-CTR-ETM",
            "kdf": "PBKDF2-HMAC-SHA256-200000",
            "salt": base64.b64encode(salt).decode("ascii"),
            "nonce": base64.b64encode(nonce).decode("ascii"),
            "ciphertext": base64.b64encode(ct).decode("ascii"),
            "mac": base64.b64encode(tag).decode("ascii"),
        }
    return json.dumps(envelope, ensure_ascii=False, indent=2).encode("utf-8")


def decrypt_bundle(blob: bytes, passphrase: str) -> dict[str, Any]:
    env = json.loads(blob.decode("utf-8"))
    if env.get("format") != "microduck-sync":
        raise ValueError("Unbekanntes Exportformat.")
    if int(env.get("version", 0)) > SCHEMA_VERSION:
        raise ValueError(f"Exportversion {env.get('version')} ist neuer als unterstützt ({SCHEMA_VERSION}).")
    salt = base64.b64decode(env["salt"])
    nonce = base64.b64decode(env["nonce"])
    ct = base64.b64decode(env["ciphertext"])
    enc_key, mac_key = _derive_keys(passphrase, salt)
    cipher = env.get("cipher")
    if cipher == "AES-256-GCM":
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore
        try:
            raw = AESGCM(enc_key).decrypt(nonce, ct, b"microduck-sync-v1")
        except Exception as ex:
            raise ValueError("Falsches Passwort oder beschädigte Datei.") from ex
    elif cipher == "HMAC-SHA256-CTR-ETM":
        expected = hmac.new(mac_key, b"microduck-sync-v1" + salt + nonce + ct, hashlib.sha256).digest()
        actual = base64.b64decode(env["mac"])
        if not hmac.compare_digest(expected, actual):
            raise ValueError("Falsches Passwort oder beschädigte Datei.")
        raw = _xor_keystream(enc_key, nonce, ct)
    else:
        raise ValueError(f"Unbekannte Verschlüsselung: {cipher}")
    return json.loads(raw.decode("utf-8"))


class MemoryStore:
    def __init__(self, db_path: Path | str, embedding_model_version: str = "color-patch-v1"):
        self.db_path = Path(db_path)
        self._is_memory = str(db_path) == ":memory:"
        if not self._is_memory:
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.embedding_model_version = embedding_model_version
        self._lock = threading.RLock()
        self.quarantined_corrupt_path: Path | None = None
        self.conn = self._open_and_verify_db(str(db_path))
        self._init_schema()

    def _quarantine_db_file(self) -> Path | None:
        if self._is_memory or not self.db_path.exists():
            return None
        ts = int(time.time() * 1000)
        corrupt_path = self.db_path.with_name(f"{self.db_path.name}.corrupt.{ts}")
        try:
            os.replace(self.db_path, corrupt_path)
            for suffix in ("-wal", "-shm"):
                sidecar = Path(f"{self.db_path}{suffix}")
                if sidecar.exists():
                    try:
                        os.replace(sidecar, Path(f"{corrupt_path}{suffix}"))
                    except Exception:
                        try:
                            sidecar.unlink()
                        except Exception:
                            pass
            self.quarantined_corrupt_path = corrupt_path
            return corrupt_path
        except Exception:
            return None

    def _open_and_verify_db(self, db_str: str) -> sqlite3.Connection:
        def _connect() -> sqlite3.Connection:
            c = sqlite3.connect(db_str, check_same_thread=False)
            c.row_factory = sqlite3.Row
            return c

        if self._is_memory:
            return _connect()

        conn: sqlite3.Connection | None = None
        try:
            conn = _connect()
            res = conn.execute("PRAGMA quick_check").fetchall()
            if not res or len(res) != 1 or str(res[0][0]).lower() != "ok":
                raise sqlite3.DatabaseError(f"PRAGMA quick_check failed: {res}")
            return conn
        except sqlite3.DatabaseError:
            if conn is not None:
                try:
                    conn.close()
                except Exception:
                    pass
            self._quarantine_db_file()
            return _connect()

    def _init_schema(self) -> None:
        with self._lock:
            self.conn.executescript(
                """
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS meta (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS routines (
                    id TEXT PRIMARY KEY,
                    trigger_phrase TEXT NOT NULL,
                    actions_json TEXT NOT NULL,
                    source TEXT NOT NULL,
                    updated_at REAL NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS objects (
                    id TEXT PRIMARY KEY,
                    label TEXT NOT NULL,
                    category TEXT NOT NULL,
                    model_version TEXT NOT NULL,
                    views_json TEXT NOT NULL,
                    source TEXT NOT NULL,
                    updated_at REAL NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS person_profiles (
                    id TEXT PRIMARY KEY,
                    display_name TEXT NOT NULL,
                    consent_given INTEGER NOT NULL,
                    model_version TEXT NOT NULL,
                    vectors_json TEXT NOT NULL,
                    created_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS memories (
                    id TEXT PRIMARY KEY,
                    kind TEXT NOT NULL DEFAULT 'episodic',
                    content TEXT NOT NULL,
                    importance REAL NOT NULL DEFAULT 0.6,
                    source TEXT NOT NULL,
                    valid_until REAL,
                    updated_at REAL NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS spatial_places (
                    id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL,
                    updated_at REAL NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS emotional_prefs (
                    id TEXT PRIMARY KEY,
                    topic TEXT NOT NULL,
                    valence REAL NOT NULL,
                    source TEXT NOT NULL,
                    updated_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS preferences (
                    key TEXT PRIMARY KEY,
                    value_json TEXT NOT NULL,
                    updated_at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS episodes (
                    id TEXT PRIMARY KEY,
                    timestamp_ms INTEGER NOT NULL,
                    summary TEXT NOT NULL,
                    person_name TEXT NOT NULL DEFAULT '',
                    object_label TEXT NOT NULL DEFAULT '',
                    mood TEXT NOT NULL DEFAULT '',
                    importance REAL NOT NULL DEFAULT 0.6,
                    recall_count INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS object_visual_profiles (
                    object_id TEXT PRIMARY KEY,
                    label TEXT NOT NULL,
                    vector_json TEXT NOT NULL,
                    updated_at REAL NOT NULL
                );
                """
            )
            # Ensure 'kind' & 'importance' columns exist on older DB files
            cols = {r[1] for r in self.conn.execute("PRAGMA table_info(memories)").fetchall()}
            if "kind" not in cols:
                self.conn.execute("ALTER TABLE memories ADD COLUMN kind TEXT NOT NULL DEFAULT 'episodic'")
            if "importance" not in cols:
                self.conn.execute("ALTER TABLE memories ADD COLUMN importance REAL NOT NULL DEFAULT 0.6")
            self.conn.execute(
                "INSERT OR IGNORE INTO meta(key, value) VALUES ('schema_version', ?)",
                (str(SCHEMA_VERSION),),
            )
            self.conn.commit()

    def close(self) -> None:
        with self._lock:
            self.conn.close()

    # ── Routines / Custom Words ──────────────────────────────────────────────

    def upsert_routine(self, routine_id: str, trigger_phrase: str, actions: list[str], source: str = "user") -> dict:
        now = time.time()
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO routines(id, trigger_phrase, actions_json, source, updated_at, deleted)
                VALUES (?, ?, ?, ?, ?, 0)
                ON CONFLICT(id) DO UPDATE SET
                    trigger_phrase=excluded.trigger_phrase,
                    actions_json=excluded.actions_json,
                    source=excluded.source,
                    updated_at=excluded.updated_at,
                    deleted=0
                """,
                (routine_id, trigger_phrase.strip(), json.dumps(actions), source, now),
            )
            self.conn.commit()
        return {"id": routine_id, "trigger_phrase": trigger_phrase.strip(), "actions": actions, "updated_at": now}

    def delete_routine(self, routine_id: str) -> bool:
        now = time.time()
        with self._lock:
            cur = self.conn.execute(
                "UPDATE routines SET deleted=1, updated_at=? WHERE id=? AND deleted=0",
                (now, routine_id),
            )
            self.conn.commit()
            return cur.rowcount > 0

    def list_routines(self, include_deleted: bool = False) -> list[dict]:
        q = "SELECT * FROM routines" + ("" if include_deleted else " WHERE deleted=0") + " ORDER BY trigger_phrase"
        with self._lock:
            rows = self.conn.execute(q).fetchall()
        out: list[dict] = []
        for r in rows:
            try:
                actions = json.loads(r["actions_json"])
                if not isinstance(actions, list):
                    continue
            except Exception:
                continue
            out.append(
                {
                    "id": r["id"],
                    "trigger_phrase": r["trigger_phrase"],
                    "actions": actions,
                    "source": r["source"],
                    "updated_at": r["updated_at"],
                    "deleted": bool(r["deleted"]),
                }
            )
        return out

    # ── Personal Objects (Multi-view feature vectors) ────────────────────────

    def upsert_object(
        self,
        obj_id: str,
        label: str,
        category: str,
        views: list[list[float]],
        source: str = "user_confirmed",
        model_version: str | None = None,
    ) -> dict:
        now = time.time()
        mv = model_version or self.embedding_model_version
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO objects(id, label, category, model_version, views_json, source, updated_at, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0)
                ON CONFLICT(id) DO UPDATE SET
                    label=excluded.label,
                    category=excluded.category,
                    model_version=excluded.model_version,
                    views_json=excluded.views_json,
                    source=excluded.source,
                    updated_at=excluded.updated_at,
                    deleted=0
                """,
                (obj_id, label.strip(), category.strip(), mv, json.dumps(views), source, now),
            )
            self.conn.commit()
        return {"id": obj_id, "label": label.strip(), "category": category.strip(), "views_count": len(views)}

    def delete_object(self, obj_id: str) -> bool:
        now = time.time()
        with self._lock:
            cur = self.conn.execute("UPDATE objects SET deleted=1, views_json='[]', updated_at=? WHERE id=? AND deleted=0", (now, obj_id))
            self.conn.commit()
            return cur.rowcount > 0

    def list_objects(self, include_deleted: bool = False) -> list[dict]:
        q = "SELECT * FROM objects" + ("" if include_deleted else " WHERE deleted=0") + " ORDER BY label"
        with self._lock:
            rows = self.conn.execute(q).fetchall()
        out: list[dict] = []
        for r in rows:
            try:
                views = json.loads(r["views_json"])
                if not isinstance(views, list):
                    continue
            except Exception:
                continue
            out.append(
                {
                    "id": r["id"],
                    "label": r["label"],
                    "category": r["category"],
                    "model_version": r["model_version"],
                    "views": views,
                    "source": r["source"],
                    "updated_at": r["updated_at"],
                    "deleted": bool(r["deleted"]),
                }
            )
        return out

    def match_object(self, query_vec: list[float], threshold: float = 0.82, margin: float = 0.06) -> dict:
        """Compare visual feature vector against stored personal objects with rejection threshold."""
        candidates = []
        for obj in self.list_objects(include_deleted=False):
            if obj["model_version"] != self.embedding_model_version or not obj["views"]:
                continue
            best = max(cosine_similarity(query_vec, v) for v in obj["views"])
            candidates.append((best, obj))
        candidates.sort(key=lambda x: x[0], reverse=True)
        if not candidates or candidates[0][0] < threshold:
            return {"matched": False, "uncertain": False, "label": None, "score": candidates[0][0] if candidates else 0.0}
        if len(candidates) > 1 and (candidates[0][0] - candidates[1][0]) < margin:
            return {
                "matched": False,
                "uncertain": True,
                "candidates": [{"id": c[1]["id"], "label": c[1]["label"], "score": round(c[0], 3)} for c in candidates[:2]],
            }
        return {"matched": True, "uncertain": False, "id": candidates[0][1]["id"], "label": candidates[0][1]["label"], "score": round(candidates[0][0], 3)}

    # ── Opt-in Person Profiles (local only, NEVER exported) ──────────────────

    def register_person(self, person_id: str, display_name: str, consent_given: bool, vectors: list[list[float]]) -> dict:
        if not consent_given:
            raise ValueError("Einwilligung der Person ist zwingend erforderlich.")
        now = time.time()
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO person_profiles(id, display_name, consent_given, model_version, vectors_json, created_at)
                VALUES (?, ?, 1, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    display_name=excluded.display_name,
                    vectors_json=excluded.vectors_json,
                    created_at=excluded.created_at
                """,
                (person_id, display_name.strip(), self.embedding_model_version, json.dumps(vectors), now),
            )
            self.conn.commit()
        return {"id": person_id, "display_name": display_name.strip(), "vectors_count": len(vectors)}

    def append_person_vectors(
        self,
        person_id: str,
        display_name: str,
        consent_given: bool,
        new_vectors: list[list[float]],
    ) -> dict:
        if not consent_given:
            raise ValueError("Einwilligung der Person ist zwingend erforderlich.")
        with self._lock:
            row = self.conn.execute(
                "SELECT vectors_json FROM person_profiles WHERE id=?",
                (person_id,),
            ).fetchone()
            existing: list[list[float]] = []
            if row:
                try:
                    parsed = json.loads(row["vectors_json"])
                    if isinstance(parsed, list):
                        existing = parsed
                except Exception:
                    existing = []
            combined = (existing + new_vectors)[-12:]
            return self.register_person(person_id, display_name, True, combined)

    def load_consented_person_vectors(self) -> list[tuple[str, list[list[float]]]]:
        with self._lock:
            rows = self.conn.execute(
                "SELECT display_name, vectors_json FROM person_profiles WHERE consent_given=1 ORDER BY display_name"
            ).fetchall()
        out: list[tuple[str, list[list[float]]]] = []
        for r in rows:
            try:
                vecs = json.loads(r["vectors_json"])
            except Exception:
                continue
            if isinstance(vecs, list) and vecs:
                out.append((r["display_name"], vecs))
        return out

    def delete_person(self, person_id: str) -> bool:
        with self._lock:
            cur = self.conn.execute("DELETE FROM person_profiles WHERE id=?", (person_id,))
            self.conn.commit()
            return cur.rowcount > 0

    def list_persons(self) -> list[dict]:
        with self._lock:
            rows = self.conn.execute("SELECT id, display_name, consent_given, created_at, vectors_json FROM person_profiles").fetchall()
        out: list[dict] = []
        for r in rows:
            try:
                vecs = json.loads(r["vectors_json"])
                if not isinstance(vecs, list):
                    continue
            except Exception:
                continue
            out.append(
                {
                    "id": r["id"],
                    "display_name": r["display_name"],
                    "consent_given": bool(r["consent_given"]),
                    "vectors_count": len(vecs),
                    "created_at": r["created_at"],
                }
            )
        return out

    def match_person(self, query_vec: list[float], enabled: bool, guest_mode: bool, threshold: float = 0.85) -> dict:
        if not enabled or guest_mode:
            return {"status": "unknown", "reason": "disabled_or_guest"}
        with self._lock:
            rows = self.conn.execute("SELECT id, display_name, vectors_json FROM person_profiles WHERE consent_given=1").fetchall()
        best_score = 0.0
        best_name = None
        for r in rows:
            try:
                vecs = json.loads(r["vectors_json"])
            except Exception:
                continue
            if not isinstance(vecs, list):
                continue
            for v in vecs:
                s = cosine_similarity(query_vec, v)
                if s > best_score:
                    best_score = s
                    best_name = r["display_name"]
        if best_name and best_score >= threshold:
            return {"status": "recognized", "name": best_name, "score": round(best_score, 3)}
        return {"status": "unknown", "score": round(best_score, 3)}

    # ── Preferences & 7-Form Explicit Memories (Episodic, Semantic, Social, Spatial, Emotional)

    def add_memory(self, mem_id: str, kind: str, content: str, importance: float = 0.7, source: str = "real_event") -> dict:
        if kind not in ("episodic", "semantic", "social", "spatial", "emotional"):
            raise ValueError(f"Unbekannte Gedächtnisform: {kind}")
        now = time.time()
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO memories(id, kind, content, importance, source, valid_until, updated_at, deleted)
                VALUES (?, ?, ?, ?, ?, NULL, ?, 0)
                ON CONFLICT(id) DO UPDATE SET
                    kind=excluded.kind,
                    content=excluded.content,
                    importance=excluded.importance,
                    source=excluded.source,
                    updated_at=excluded.updated_at,
                    deleted=0
                """,
                (mem_id, kind, content.strip(), max(0.0, min(1.0, importance)), source, now),
            )
            self.conn.commit()
        return {"id": mem_id, "kind": kind, "content": content.strip(), "importance": importance, "updated_at": now}

    def delete_memory(self, mem_id: str) -> bool:
        with self._lock:
            cur = self.conn.execute("UPDATE memories SET deleted=1, updated_at=? WHERE id=? AND deleted=0", (time.time(), mem_id))
            self.conn.commit()
            return cur.rowcount > 0

    def list_memories(self, include_deleted: bool = False) -> list[dict]:
        q = "SELECT * FROM memories" + ("" if include_deleted else " WHERE deleted=0") + " ORDER BY updated_at DESC"
        with self._lock:
            rows = self.conn.execute(q).fetchall()
        return [
            {
                "id": r["id"],
                "kind": r["kind"],
                "content": r["content"],
                "importance": r["importance"],
                "source": r["source"],
                "updated_at": r["updated_at"],
                "deleted": bool(r["deleted"]),
            }
            for r in rows
        ]

    def set_pref(self, key: str, value: Any) -> None:
        with self._lock:
            self.conn.execute(
                "INSERT INTO preferences(key, value_json, updated_at) VALUES (?, ?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json, updated_at=excluded.updated_at",
                (key, json.dumps(value, ensure_ascii=False), time.time()),
            )
            self.conn.commit()

    def get_prefs(self) -> dict[str, Any]:
        with self._lock:
            rows = self.conn.execute("SELECT key, value_json, updated_at FROM preferences").fetchall()
        out: dict[str, Any] = {}
        for r in rows:
            try:
                val = json.loads(r["value_json"])
            except Exception:
                continue
            out[r["key"]] = {"value": val, "updated_at": r["updated_at"]}
        return out

    # ── v4.0 Episodic Memory (Verified Shared Experiences, Anti-Hallucination) ─

    def add_episode(
        self,
        summary: str,
        *,
        person_name: str = "",
        object_label: str = "",
        mood: str = "",
        importance: float = 0.6,
        episode_id: str | None = None,
        timestamp_ms: int | None = None,
    ) -> dict[str, Any]:
        clean_summary = (summary or "").strip()
        if not clean_summary:
            raise ValueError("Episoden-Zusammenfassung darf nicht leer sein.")
        ts = int(time.time() * 1000) if timestamp_ms is None else int(timestamp_ms)
        eid = (episode_id or f"ep-{ts}-{secrets.token_hex(3)}").strip()
        imp = max(0.0, min(1.0, float(importance)))
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO episodes(id, timestamp_ms, summary, person_name, object_label, mood, importance, recall_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0)
                ON CONFLICT(id) DO UPDATE SET
                    timestamp_ms=excluded.timestamp_ms,
                    summary=excluded.summary,
                    person_name=excluded.person_name,
                    object_label=excluded.object_label,
                    mood=excluded.mood,
                    importance=excluded.importance
                """,
                (eid, ts, clean_summary, (person_name or "").strip(), (object_label or "").strip(), (mood or "").strip(), imp),
            )
            self.conn.commit()
        return {
            "id": eid,
            "timestamp_ms": ts,
            "summary": clean_summary,
            "person_name": (person_name or "").strip(),
            "object_label": (object_label or "").strip(),
            "mood": (mood or "").strip(),
            "importance": imp,
            "recall_count": 0,
        }

    def list_episodes(self, limit: int = 50, person_name: str | None = None) -> list[dict[str, Any]]:
        lim = max(1, min(500, int(limit)))
        with self._lock:
            if person_name and person_name.strip():
                rows = self.conn.execute(
                    "SELECT * FROM episodes WHERE lower(person_name)=lower(?) ORDER BY timestamp_ms DESC LIMIT ?",
                    (person_name.strip(), lim),
                ).fetchall()
            else:
                rows = self.conn.execute(
                    "SELECT * FROM episodes ORDER BY timestamp_ms DESC LIMIT ?",
                    (lim,),
                ).fetchall()
        return [
            {
                "id": r["id"],
                "timestamp_ms": int(r["timestamp_ms"]),
                "summary": r["summary"],
                "person_name": r["person_name"],
                "object_label": r["object_label"],
                "mood": r["mood"],
                "importance": float(r["importance"]),
                "recall_count": int(r["recall_count"]),
            }
            for r in rows
        ]

    def delete_episode(self, episode_id: str) -> bool:
        with self._lock:
            cur = self.conn.execute("DELETE FROM episodes WHERE id=?", (str(episode_id),))
            self.conn.commit()
            return cur.rowcount > 0

    def record_episode_recall(self, episode_id: str) -> dict[str, Any] | None:
        with self._lock:
            cur = self.conn.execute(
                "UPDATE episodes SET recall_count = recall_count + 1 WHERE id=?",
                (str(episode_id),),
            )
            self.conn.commit()
            if cur.rowcount <= 0:
                return None
            r = self.conn.execute("SELECT * FROM episodes WHERE id=?", (str(episode_id),)).fetchone()
            if r is None:
                return None
            return {
                "id": r["id"],
                "timestamp_ms": int(r["timestamp_ms"]),
                "summary": r["summary"],
                "person_name": r["person_name"],
                "object_label": r["object_label"],
                "mood": r["mood"],
                "importance": float(r["importance"]),
                "recall_count": int(r["recall_count"]),
            }

    def build_verified_episodic_context(self, limit: int = 5, person_name: str | None = None) -> str:
        """Build an anti-hallucination episodic memory prompt block from verified stored episodes only."""
        rule = (
            "WICHTIGE GEDÄCHTNISREGEL (Anti-Halluzination): Erfinde NIEMALS gemeinsame Erlebnisse! "
            "Beziehe dich ausschließlich auf die unten stehenden verifizierten Episoden."
        )
        eps = self.list_episodes(limit=limit, person_name=person_name)
        if not eps:
            return f"{rule} Aktuell sind keine verifizierten gemeinsamen Episoden gespeichert."
        lines = [rule, "Verifizierte gemeinsame Erlebnisse:"]
        for ep in eps:
            meta_parts: list[str] = []
            if ep["person_name"]:
                meta_parts.append(f"Person: {ep['person_name']}")
            if ep["object_label"]:
                meta_parts.append(f"Objekt: {ep['object_label']}")
            if ep["mood"]:
                meta_parts.append(f"Stimmung: {ep['mood']}")
            suffix = f" ({', '.join(meta_parts)})" if meta_parts else ""
            lines.append(f"- {ep['summary']}{suffix}")
        return "\n".join(lines)

    # ── v4.0 Visual Object Profiles (96-D Offline Descriptors) ───────────────

    def upsert_object_visual_vector(self, object_id: str, label: str, vector: list[float]) -> dict[str, Any]:
        oid = (object_id or "").strip()
        lbl = (label or "").strip()
        if not oid or not lbl:
            raise ValueError("object_id und label dürfen nicht leer sein.")
        if not isinstance(vector, list) or not vector:
            raise ValueError("Visueller Merkmalsvektor darf nicht leer sein.")
        clean_vec = [float(v) for v in vector]
        now = time.time()
        with self._lock:
            self.conn.execute(
                """
                INSERT INTO object_visual_profiles(object_id, label, vector_json, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(object_id) DO UPDATE SET
                    label=excluded.label,
                    vector_json=excluded.vector_json,
                    updated_at=excluded.updated_at
                """,
                (oid, lbl, json.dumps(clean_vec), now),
            )
            self.conn.commit()
        return {"object_id": oid, "label": lbl, "dim": len(clean_vec), "updated_at": now}

    def list_object_visual_vectors(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self.conn.execute(
                "SELECT object_id, label, vector_json, updated_at FROM object_visual_profiles ORDER BY label"
            ).fetchall()
        out: list[dict[str, Any]] = []
        for r in rows:
            try:
                vec = json.loads(r["vector_json"])
                if not isinstance(vec, list) or not vec:
                    continue
            except Exception:
                continue
            out.append(
                {
                    "object_id": r["object_id"],
                    "label": r["label"],
                    "vector": vec,
                    "dim": len(vec),
                    "updated_at": float(r["updated_at"]),
                }
            )
        return out

    # ── Encrypted Sync Export / Preview / Import with Tombstone Conflict Merge

    def export_payload(self) -> dict[str, Any]:
        # NEVER includes API keys, robot pairing keys, or biometric person_profiles!
        with self._lock:
            safe_prefs = {
                k: {**v, "value": _strip_secret_fields(v["value"])}
                for k, v in self.get_prefs().items()
                if not _is_secret_key(k)
            }
            return {
                "schema_version": SCHEMA_VERSION,
                "exported_at": time.time(),
                "embedding_model_version": self.embedding_model_version,
                "routines": self.list_routines(include_deleted=True),
                "objects": self.list_objects(include_deleted=True),
                "preferences": safe_prefs,
                "excluded_by_policy": ["robot_pairing_keys", "person_profiles", "api_keys"],
            }

    def export_encrypted(self, passphrase: str) -> bytes:
        return encrypt_bundle(self.export_payload(), passphrase)

    def preview_import(self, blob: bytes, passphrase: str) -> dict[str, Any]:
        payload = decrypt_bundle(blob, passphrase)
        with self._lock:
            local_r = {r["id"]: r for r in self.list_routines(include_deleted=True)}

        r_add, r_update, r_delete, r_skip = 0, 0, 0, 0
        for r in payload.get("routines", []):
            loc = local_r.get(r["id"])
            if loc is None:
                if r.get("deleted"):
                    r_delete += 1
                else:
                    r_add += 1
            elif r["updated_at"] > loc["updated_at"]:
                if r.get("deleted"):
                    r_delete += 1
                else:
                    r_update += 1
            else:
                r_skip += 1

        o_compatible, o_relearn = 0, 0
        for o in payload.get("objects", []):
            if o.get("deleted"):
                continue
            if o.get("model_version") == self.embedding_model_version:
                o_compatible += 1
            else:
                o_relearn += 1

        return {
            "schema_version": payload.get("schema_version"),
            "routines": {"add": r_add, "update": r_update, "tombstone": r_delete, "skip_older": r_skip},
            "objects": {"compatible": o_compatible, "needs_relearn": o_relearn},
            "preferences_count": len(payload.get("preferences", {})),
        }

    def _sanitize_imported_pref(self, key: str, value: Any) -> tuple[bool, Any]:
        if _is_secret_key(key):
            return False, None
        clean_val = _strip_secret_fields(value)
        if key == "provider_configs_v2" and isinstance(clean_val, dict):
            from .providers import validate_provider_url

            validated: dict[str, Any] = {}
            for prov, cfg in clean_val.items():
                if not isinstance(cfg, dict):
                    continue
                base_url = str(cfg.get("base_url") or "")
                ok, _ = validate_provider_url(str(prov), base_url)
                if ok:
                    validated[str(prov)] = cfg
            return True, validated
        if key == "custom_models" and isinstance(clean_val, list):
            from .providers import validate_provider_url

            validated_models: list[Any] = []
            for item in clean_val:
                if not isinstance(item, dict):
                    continue
                prov = str(item.get("provider") or "")
                mapped = "local_lan" if prov == "local" else prov
                ep = str(item.get("endpoint") or "")
                ok, _ = validate_provider_url(mapped, ep)
                if ok:
                    validated_models.append(item)
            return True, validated_models
        return True, clean_val

    def apply_import(self, blob: bytes, passphrase: str) -> dict[str, Any]:
        payload = decrypt_bundle(blob, passphrase)
        with self._lock:
            local_r = {r["id"]: r for r in self.list_routines(include_deleted=True)}
            local_o = {o["id"]: o for o in self.list_objects(include_deleted=True)}
            local_p = self.get_prefs()

            applied: dict[str, Any] = {
                "routines": 0,
                "objects": 0,
                "objects_needs_relearn": [],
                "preferences": 0,
                "rejected_preferences": [],
            }

            for r in payload.get("routines", []):
                loc = local_r.get(r["id"])
                if loc is not None and loc["updated_at"] >= r["updated_at"]:
                    continue  # Newer local state or tombstone ALWAYS wins -> no resurrection!
                self.conn.execute(
                    """
                    INSERT INTO routines(id, trigger_phrase, actions_json, source, updated_at, deleted)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        trigger_phrase=excluded.trigger_phrase,
                        actions_json=excluded.actions_json,
                        source=excluded.source,
                        updated_at=excluded.updated_at,
                        deleted=excluded.deleted
                    """,
                    (r["id"], r["trigger_phrase"], json.dumps(r["actions"]), r.get("source", "sync"), r["updated_at"], 1 if r.get("deleted") else 0),
                )
                applied["routines"] += 1

            for o in payload.get("objects", []):
                loc = local_o.get(o["id"])
                if loc is not None and loc["updated_at"] >= o["updated_at"]:
                    continue
                compatible = o.get("model_version") == self.embedding_model_version
                views_to_store = o.get("views", []) if (compatible and not o.get("deleted")) else []
                if not compatible and not o.get("deleted"):
                    applied["objects_needs_relearn"].append(o["label"])
                self.conn.execute(
                    """
                    INSERT INTO objects(id, label, category, model_version, views_json, source, updated_at, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        label=excluded.label,
                        category=excluded.category,
                        model_version=excluded.model_version,
                        views_json=excluded.views_json,
                        source=excluded.source,
                        updated_at=excluded.updated_at,
                        deleted=excluded.deleted
                    """,
                    (o["id"], o["label"], o.get("category", "objekt"), self.embedding_model_version, json.dumps(views_to_store), o.get("source", "sync"), o["updated_at"], 1 if o.get("deleted") else 0),
                )
                applied["objects"] += 1

            for k, entry in payload.get("preferences", {}).items():
                if not isinstance(entry, dict) or "updated_at" not in entry or "value" not in entry:
                    continue
                ok_pref, sanitized_val = self._sanitize_imported_pref(str(k), entry["value"])
                if not ok_pref:
                    applied["rejected_preferences"].append(str(k))
                    continue
                loc = local_p.get(k)
                if loc is not None and loc["updated_at"] >= entry["updated_at"]:
                    continue
                self.conn.execute(
                    "INSERT INTO preferences(key, value_json, updated_at) VALUES (?, ?, ?) "
                    "ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json, updated_at=excluded.updated_at",
                    (k, json.dumps(sanitized_val, ensure_ascii=False), entry["updated_at"]),
                )
                applied["preferences"] += 1

            self.conn.commit()
            return applied
