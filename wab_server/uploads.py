"""Receiving files from the phone. Nothing here ever deletes a user's file."""

from __future__ import annotations

import contextlib
import filecmp
import hashlib
import os
import re
import sqlite3
import tempfile
from pathlib import Path, PurePosixPath

CHUNK_SIZE = 1024 * 1024
MAX_FILE_SIZE = 8 * 1024**3
# What the phone may send: the three WhatsApp folders, and its contact list (phone,name).
_ALLOWED_TOP = ("Databases", "Backups", "Media")
CONTACTS_PATH = "contacts.csv"
# Contact pictures, named by phone number as the viewer expects them.
_AVATAR_RE = re.compile(r"Avatars/[0-9]{6,15}\.jpg")
_WINDOWS_RESERVED = {"con", "prn", "aux", "nul"} | {
    f"{n}{i}" for n in ("com", "lpt") for i in range(1, 10)
}


class UploadError(ValueError):
    pass


def resolve_name(phone_dir: Path, rel_path: str) -> Path:
    """Map a path sent by the phone to a path under `phone_dir`, or raise UploadError."""
    if rel_path == CONTACTS_PATH:
        return phone_dir / CONTACTS_PATH
    if _AVATAR_RE.fullmatch(rel_path):
        return phone_dir / PurePosixPath(rel_path)
    parts = rel_path.split("/")
    if len(parts) < 2 or parts[0] not in _ALLOWED_TOP or len(rel_path) > 1000:
        raise UploadError("path not allowed")
    for part in parts:
        if (
            not part.rstrip(". ")  # also "." and ".."
            or any(c in '\\:*?"<>|' or ord(c) < 32 for c in part)
            or part.split(".")[0].lower() in _WINDOWS_RESERVED
        ):
            raise UploadError("path not allowed")
    if os.name == "nt":
        # Windows drops these when opening a file, so the archiver finds the file by its full name.
        parts = [part.rstrip(". ") for part in parts]
    return phone_dir / "WhatsApp" / PurePosixPath(*parts)


def resolve(phone_dir: Path, rel_path: str) -> Path:
    """Like `resolve_name`, and also make sure that no link leads out of `phone_dir`."""
    target = resolve_name(phone_dir, rel_path)
    root = phone_dir.resolve()
    if not target.resolve().is_relative_to(root):
        raise UploadError("path not allowed")
    return target


def check_name_is_free(
    phone_dir: Path, rel_path: str, received: dict[str, tuple[int, int]]
) -> None:
    """Raise if another file from the phone is stored under the same name ("a" and "a." on Windows)."""
    target = resolve(phone_dir, rel_path)
    for other in received:
        if other != rel_path and resolve_name(phone_dir, other) == target:
            raise UploadError("name conflict")


def missing(
    phone_dir: Path, files: list, received: dict[str, tuple[int, int]]
) -> tuple[list[str], list[str]]:
    """Return the paths to send, whose size or date differ from what was received, and the paths
    that cannot be stored. One bad name must not stop the whole backup."""
    result, rejected = [], []
    for entry in files:
        if not isinstance(entry, dict) or not isinstance(entry.get("path"), str):
            raise UploadError("bad file entry")
        size, mtime_ms = entry.get("size"), entry.get("mtime_ms")
        if type(size) is not int or type(mtime_ms) is not int:
            raise UploadError("bad file entry")
        path = entry["path"]
        try:
            target = resolve(phone_dir, path)
        except UploadError:
            rejected.append(path)
            continue
        if received.get(path) != (size, mtime_ms) or not target.is_file():
            result.append(path)
    return result, rejected


def share_with_archive(phone_dir: Path, archive_dir: Path) -> int:
    """Store each media file once: make the phone's copy and the archive's copy the same file.

    Both names stay, as hard links, and only after comparing the contents byte by byte. The shared
    file keeps the archive's date, so the date from the phone is kept in the `received` table.
    Returns the number of bytes freed.
    """
    incoming = phone_dir / ".incoming"
    incoming.mkdir(parents=True, exist_ok=True, mode=0o700)
    link = incoming / "link"
    freed = 0
    db_uri = (archive_dir / ".wa_media_archiver.db").as_uri() + "?mode=ro"
    with contextlib.closing(sqlite3.connect(db_uri, uri=True)) as conn:
        rows = conn.execute("SELECT original_path, archive_path FROM archive_copies").fetchall()
    for original_path, archive_path in rows:
        try:
            sent = resolve(phone_dir, original_path)
            kept = archive_dir / archive_path
            sent_stat, kept_stat = sent.stat(), kept.stat()
            if (
                sent_stat.st_size != kept_stat.st_size
                or os.path.samestat(sent_stat, kept_stat)
                or not filecmp.cmp(sent, kept, shallow=False)
            ):
                continue
            link.unlink(missing_ok=True)
            os.link(kept, link)
            os.replace(link, sent)
            # A file that was already shared with another copy frees nothing.
            freed += sent_stat.st_size if sent_stat.st_nlink == 1 else 0
        except (OSError, UploadError):
            continue  # keeping two copies is always safe
    return freed


def receive(
    phone_dir: Path, rel_path: str, stream, size: int, sha256: str | None, mtime_ms: int
) -> None:
    """Store one file; it appears under its name only after all of it arrived and was verified."""
    if not 0 <= size <= MAX_FILE_SIZE:
        raise UploadError("bad size")
    if not 0 <= mtime_ms < 2**43:
        raise UploadError("bad modification time")
    target = resolve(phone_dir, rel_path)
    incoming = phone_dir / ".incoming"
    incoming.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, tmp = tempfile.mkstemp(dir=incoming)
    try:
        digest = hashlib.sha256()
        remaining = size
        with os.fdopen(fd, "wb") as out:
            while remaining:
                chunk = stream.read(min(CHUNK_SIZE, remaining))
                if not chunk:
                    raise UploadError("incomplete upload")
                digest.update(chunk)
                out.write(chunk)
                remaining -= len(chunk)
            out.flush()
            os.fsync(out.fileno())
        if sha256 is not None and digest.hexdigest() != sha256.lower():
            raise UploadError("checksum mismatch")
        os.utime(tmp, ns=(mtime_ms * 10**6, mtime_ms * 10**6))
        target.parent.mkdir(parents=True, exist_ok=True)
        os.replace(tmp, target)
    finally:
        with contextlib.suppress(OSError):
            os.unlink(tmp)
