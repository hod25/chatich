"""Users, sessions, device tokens and per-user folders."""

from __future__ import annotations

import contextlib
import hashlib
import os
import re
import secrets
import sqlite3
import time
from pathlib import Path

from werkzeug.security import check_password_hash, generate_password_hash

SESSION_SECONDS = 30 * 24 * 3600
MIN_PASSWORD_LENGTH = 10
_USERNAME_RE = re.compile(r"[a-z0-9][a-z0-9_-]{0,31}")
_KEY_RE = re.compile(r"[0-9a-f]{64}")
# Compared against when the user does not exist, so both cases take the same time.
_DUMMY_HASH = generate_password_hash(secrets.token_hex(16))

_SCHEMA = """
CREATE TABLE IF NOT EXISTS users (
    id INTEGER PRIMARY KEY,
    username TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS tokens (
    token_hash TEXT PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('session', 'device')),
    name TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    expires_at INTEGER
);
CREATE TABLE IF NOT EXISTS runs (
    id INTEGER PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    started_at INTEGER NOT NULL,
    finished_at INTEGER,
    status TEXT NOT NULL CHECK (status IN ('running', 'ok', 'failed')),
    detail TEXT NOT NULL DEFAULT ''
);
-- What the phone sent. The files themselves cannot tell: see uploads.share_with_archive.
CREATE TABLE IF NOT EXISTS received (
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    path TEXT NOT NULL,
    size INTEGER NOT NULL,
    mtime_ms INTEGER NOT NULL,
    PRIMARY KEY (user_id, path)
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS settings (
    name TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
"""


# Added after the first version; servers that are already running get them on the next start.
_NEW_COLUMNS = {
    ("users", "is_admin"): "INTEGER NOT NULL DEFAULT 0",
    ("users", "disabled"): "INTEGER NOT NULL DEFAULT 0",
    ("users", "quota_bytes"): "INTEGER",
    ("tokens", "last_used_at"): "INTEGER",
}


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class Store:
    def __init__(self, data_dir: Path):
        self.data_dir = data_dir.resolve()
        self.data_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.db_path = self.data_dir / "server.db"
        with self._connect() as conn:
            # Reading must never block recording an upload. Needs a local disk, not a network share.
            conn.execute("PRAGMA journal_mode = WAL")
            conn.executescript(_SCHEMA)
            for (table, column), kind in _NEW_COLUMNS.items():
                if column not in {r["name"] for r in conn.execute(f"PRAGMA table_info({table})")}:
                    conn.execute(f"ALTER TABLE {table} ADD COLUMN {column} {kind}")
                    if column == "is_admin":
                        conn.execute(
                            "UPDATE users SET is_admin = 1 WHERE id = (SELECT MIN(id) FROM users)"
                        )
            # A run cannot survive a server restart.
            conn.execute(
                "UPDATE runs SET status = 'failed', finished_at = ?, detail = 'interrupted' "
                "WHERE status = 'running'",
                (int(time.time()),),
            )

    @contextlib.contextmanager
    def _connect(self):
        conn = sqlite3.connect(self.db_path, timeout=10)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA foreign_keys = ON")
        try:
            with conn:
                yield conn
        finally:
            conn.close()

    # -- users -----------------------------------------------------------------

    @staticmethod
    def _check_new_login(username: str, password: str) -> None:
        if not _USERNAME_RE.fullmatch(username):
            raise ValueError("Username: 1-32 characters, a-z, 0-9, '-' or '_'.")
        if len(password) < MIN_PASSWORD_LENGTH:
            raise ValueError(f"Password: at least {MIN_PASSWORD_LENGTH} characters.")

    def has_users(self) -> bool:
        with self._connect() as conn:
            return conn.execute("SELECT 1 FROM users LIMIT 1").fetchone() is not None

    def is_admin(self, user_id: int) -> bool:
        with self._connect() as conn:
            row = conn.execute("SELECT is_admin FROM users WHERE id = ?", (user_id,)).fetchone()
        return bool(row and row["is_admin"])

    def users(self) -> list[dict]:
        """Everything an administrator sees about the users. Nothing from their chats."""
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT id, username, is_admin, disabled, quota_bytes, "
                "(SELECT COALESCE(SUM(size), 0) FROM received WHERE user_id = users.id) AS used, "
                "(SELECT MAX(finished_at) FROM runs WHERE user_id = users.id AND status = 'ok') "
                "AS last_success_at, "
                "(SELECT status FROM runs WHERE user_id = users.id ORDER BY id DESC LIMIT 1) "
                "AS last_status FROM users ORDER BY id"
            )
            return [dict(r) for r in rows]

    def add_user(
        self, username: str, password: str, *, first: bool = False, admin: bool = False
    ) -> int | None:
        """Add a user. None if the name is taken or, with `first`, if the server has any user.
        The first user is always an administrator."""
        self._check_new_login(username, password)
        # One statement, so that two people setting up at once cannot both become the first.
        # An id is never used again: files of a deleted user must not reach a new one.
        condition = "NOT EXISTS (SELECT 1 FROM users)" if first else "1"
        with self._connect() as conn:
            done = conn.execute(
                "INSERT OR IGNORE INTO users (id, username, password_hash, is_admin) "
                "SELECT 1 + MAX((SELECT COALESCE(MAX(id), 0) FROM users), COALESCE("
                "(SELECT CAST(value AS INTEGER) FROM settings WHERE name = 'last_id'), 0)), "
                f"?, ?, ? OR NOT EXISTS (SELECT 1 FROM users) WHERE {condition}",
                (username, generate_password_hash(password), admin),
            )
            return done.lastrowid if done.rowcount == 1 else None

    def set_password(self, username: str, password: str) -> int:
        """Create the user, or change the password and sign out everywhere."""
        added = self.add_user(username, password)
        if added is not None:
            return added
        with self._connect() as conn:
            conn.execute(
                "UPDATE users SET password_hash = ? WHERE username = ?",
                (generate_password_hash(password), username),
            )
            user_id = conn.execute(
                "SELECT id FROM users WHERE username = ?", (username,)
            ).fetchone()[0]
            conn.execute("DELETE FROM tokens WHERE user_id = ?", (user_id,))
        return user_id

    def set_admin(self, user_id: int, admin: bool) -> None:
        with self._connect() as conn:
            conn.execute("UPDATE users SET is_admin = ? WHERE id = ?", (admin, user_id))

    def set_disabled(self, user_id: int, disabled: bool) -> None:
        """A disabled user is signed out everywhere and cannot sign in. The data stays."""
        with self._connect() as conn:
            conn.execute("UPDATE users SET disabled = ? WHERE id = ?", (disabled, user_id))
            if disabled:
                conn.execute("DELETE FROM tokens WHERE user_id = ?", (user_id,))

    def set_quota(self, user_id: int, quota_bytes: int | None) -> None:
        with self._connect() as conn:
            conn.execute("UPDATE users SET quota_bytes = ? WHERE id = ?", (quota_bytes, user_id))

    def delete_user(self, user_id: int) -> Path | None:
        """Forget the user. Returns the folder that is left to erase, already out of the way."""
        folder = self.user_dir(user_id)
        trash = None
        if folder.exists():
            trash = folder.with_name(f"deleted-{user_id}-{secrets.token_hex(4)}")
            folder.rename(trash)  # on Windows this fails as a whole while a file in it is open
        with self._connect() as conn:
            conn.execute(
                "INSERT OR REPLACE INTO settings SELECT 'last_id', MAX(id) FROM "
                "(SELECT id FROM users UNION SELECT CAST(value AS INTEGER) FROM settings "
                "WHERE name = 'last_id')"
            )
            conn.execute("DELETE FROM users WHERE id = ?", (user_id,))
        return trash

    def storage(self, user_id: int) -> tuple[int, int | None]:
        """Bytes received from the phone, and the limit if there is one."""
        with self._connect() as conn:
            row = conn.execute(
                "SELECT (SELECT COALESCE(SUM(size), 0) FROM received WHERE user_id = users.id), "
                "quota_bytes FROM users WHERE id = ?",
                (user_id,),
            ).fetchone()
        return row[0], row[1]

    def over_quota(self, user_id: int, path: str, size: int) -> bool:
        """Would this file, in place of an earlier one of the same name, pass the user's limit?"""
        with self._connect() as conn:
            row = conn.execute("SELECT quota_bytes FROM users WHERE id = ?", (user_id,)).fetchone()
            if row is None or row[0] is None:
                return False
            used = conn.execute(
                "SELECT COALESCE(SUM(size), 0) FROM received WHERE user_id = ? AND path != ?",
                (user_id, path),
            ).fetchone()[0]
        return used + size > row[0]

    # -- server settings -------------------------------------------------------

    def setting(self, name: str, default: str = "") -> str:
        with self._connect() as conn:
            row = conn.execute("SELECT value FROM settings WHERE name = ?", (name,)).fetchone()
        return row["value"] if row else default

    def set_setting(self, name: str, value: str) -> None:
        with self._connect() as conn:
            conn.execute("INSERT OR REPLACE INTO settings VALUES (?, ?)", (name, value))

    def check_login(self, username: str, password: str) -> int | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT id, password_hash FROM users WHERE username = ? AND NOT disabled",
                (username,),
            ).fetchone()
        ok = check_password_hash(row["password_hash"] if row else _DUMMY_HASH, password)
        return row["id"] if row and ok else None

    def username(self, user_id: int) -> str:
        with self._connect() as conn:
            return conn.execute("SELECT username FROM users WHERE id = ?", (user_id,)).fetchone()[0]

    # -- tokens ----------------------------------------------------------------

    def new_token(self, user_id: int, kind: str, name: str = "") -> str:
        token = secrets.token_urlsafe(32)
        now = int(time.time())
        with self._connect() as conn:
            conn.execute("DELETE FROM tokens WHERE expires_at < ?", (now,))
            conn.execute(
                "INSERT INTO tokens (token_hash, user_id, kind, name, created_at, expires_at) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (
                    _hash_token(token),
                    user_id,
                    kind,
                    name[:100],
                    now,
                    now + SESSION_SECONDS if kind == "session" else None,
                ),
            )
        return token

    def user_for_token(self, token: str, kind: str) -> int | None:
        now = int(time.time())
        with self._connect() as conn:
            row = conn.execute(
                "SELECT user_id, last_used_at FROM tokens WHERE token_hash = ? AND kind = ? "
                "AND (expires_at IS NULL OR expires_at >= ?)",
                (_hash_token(token), kind, now),
            ).fetchone()
            # Once an hour is enough to tell which devices are in use.
            if row and now - (row["last_used_at"] or 0) > 3600:
                conn.execute(
                    "UPDATE tokens SET last_used_at = ? WHERE token_hash = ?",
                    (now, _hash_token(token)),
                )
        return row["user_id"] if row else None

    def new_app_session(self, user_id: int, device_token: str) -> str:
        """A web session for the phone app; replaces its previous one and ends with the device token."""
        name = self._app_session_name(device_token)
        with self._connect() as conn:
            conn.execute("DELETE FROM tokens WHERE kind = 'session' AND name = ?", (name,))
        return self.new_token(user_id, "session", name)

    @staticmethod
    def _app_session_name(device_token: str) -> str:
        return f"app:{_hash_token(device_token)}"

    def revoke_token(self, token: str) -> None:
        with self._connect() as conn:
            conn.execute(
                "DELETE FROM tokens WHERE token_hash = ? OR (kind = 'session' AND name = ?)",
                (_hash_token(token), self._app_session_name(token)),
            )

    def devices(self, user_id: int, current: str | None) -> list[dict]:
        """Phones and browsers that are signed in. `current` is the token of the one asking."""
        here = _hash_token(current) if current else None
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT rowid AS id, kind, name, created_at, last_used_at, token_hash FROM tokens "
                "WHERE user_id = ? AND name NOT LIKE 'app:%' "
                "AND (expires_at IS NULL OR expires_at >= ?) "
                "ORDER BY token_hash = ? DESC, COALESCE(last_used_at, created_at) DESC, kind",
                (user_id, int(time.time()), here),
            ).fetchall()
        return [
            {
                "id": r["id"],
                "phone": r["kind"] == "device",
                "name": r["name"],
                "used": r["last_used_at"] or r["created_at"],
                "here": r["token_hash"] == here,
            }
            for r in rows
        ]

    def revoke_device(self, user_id: int, device_id: int) -> None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT token_hash FROM tokens WHERE rowid = ? AND user_id = ?",
                (device_id, user_id),
            ).fetchone()
            if row:
                conn.execute(
                    "DELETE FROM tokens WHERE token_hash = ? OR name = ?",
                    (row["token_hash"], f"app:{row['token_hash']}"),
                )

    # -- runs ------------------------------------------------------------------

    def start_run(self, user_id: int) -> int:
        with self._connect() as conn:
            return conn.execute(
                "INSERT INTO runs (user_id, started_at, status) VALUES (?, ?, 'running')",
                (user_id, int(time.time())),
            ).lastrowid

    def finish_run(self, run_id: int, ok: bool, detail: str = "") -> None:
        with self._connect() as conn:
            conn.execute(
                "UPDATE runs SET status = ?, finished_at = ?, detail = ? WHERE id = ?",
                ("ok" if ok else "failed", int(time.time()), detail, run_id),
            )

    def run_summary(self, user_id: int) -> dict:
        with self._connect() as conn:
            last = conn.execute(
                "SELECT status, started_at, finished_at, detail FROM runs WHERE user_id = ? "
                "ORDER BY id DESC LIMIT 1",
                (user_id,),
            ).fetchone()
            good = conn.execute(
                "SELECT MAX(finished_at) FROM runs WHERE user_id = ? AND status = 'ok'", (user_id,)
            ).fetchone()[0]
        return {"last_run": dict(last) if last else None, "last_success_at": good}

    def recent_runs(self, user_id: int, count: int = 5) -> list[dict]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT status, started_at FROM runs WHERE user_id = ? ORDER BY id DESC LIMIT ?",
                (user_id, count),
            )
            return [dict(r) for r in rows]

    # -- received files --------------------------------------------------------

    def record_received(self, user_id: int, path: str, size: int, mtime_ms: int) -> None:
        with self._connect() as conn:
            conn.execute(
                "INSERT OR REPLACE INTO received VALUES (?, ?, ?, ?)",
                (user_id, path, size, mtime_ms),
            )

    def update_dates(self, user_id: int, files: list[dict]) -> None:
        """Only for media that is already here with the same size."""
        with self._connect() as conn:
            conn.executemany(
                "UPDATE received SET mtime_ms = ? WHERE user_id = ? AND path = ? AND size = ? "
                "AND path LIKE 'Media/%'",
                [(f["mtime_ms"], user_id, f["path"], f["size"]) for f in files],
            )

    def was_received(self, user_id: int, path: str) -> bool:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT 1 FROM received WHERE user_id = ? AND path = ?", (user_id, path)
            ).fetchone()
        return row is not None

    def received(self, user_id: int) -> dict[str, tuple[int, int]]:
        """Path -> (size, mtime_ms) as the phone reported them."""
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT path, size, mtime_ms FROM received WHERE user_id = ?", (user_id,)
            )
            return {r["path"]: (r["size"], r["mtime_ms"]) for r in rows}

    # -- per-user files ----------------------------------------------------------

    def user_dir(self, user_id: int) -> Path:
        return self.data_dir / "users" / str(user_id)

    def phone_dir(self, user_id: int) -> Path:
        return self.user_dir(user_id) / "phone"

    def archive_dir(self, user_id: int) -> Path:
        return self.user_dir(user_id) / "archive"

    def key_path(self, user_id: int) -> Path:
        return self.user_dir(user_id) / "backup.key"

    def set_key(self, user_id: int, key: str) -> None:
        key = re.sub(r"[\s-]", "", key).lower()
        if not _KEY_RE.fullmatch(key):
            raise ValueError("The backup key must have exactly 64 characters (0-9, a-f).")
        path = self.key_path(user_id)
        path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        tmp = path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="ascii") as f:
            f.write(key)
        os.replace(tmp, path)
