"""Giving a backup back: which files WhatsApp needs on a phone, and earlier backups kept aside."""

from __future__ import annotations

import contextlib
import os
import re
import shutil
import time
from pathlib import Path

from . import uploads
from .store import Store

DATABASE = "Databases/msgstore.db.crypt15"
_VERSION_RE = re.compile(r"[0-9]{8}-[0-9]{6}")


def _databases(store: Store, user_id: int) -> Path:
    return store.phone_dir(user_id) / "WhatsApp" / "Databases"


def _kept(store: Store, user_id: int) -> Path:
    return store.user_dir(user_id) / "kept"


def keep(store: Store, user_id: int) -> None:
    """Set the current backup aside with its key, before something else takes its place.

    Hard links, so this takes no space until the new backup arrives.
    """
    source, key = _databases(store, user_id), store.key_path(user_id)
    database = source / Path(DATABASE).name
    if not database.is_file() or not key.is_file():
        return
    kept = _kept(store, user_id)
    for old in kept.glob(f"*/{database.name}"):
        if os.path.samefile(old, database):
            return
    name = time.strftime("%Y%m%d-%H%M%S", time.localtime(database.stat().st_mtime))
    if (kept / name).exists():
        return
    part = kept / f"{name}.part"
    shutil.rmtree(part, ignore_errors=True)
    part.mkdir(parents=True, mode=0o700)
    for file in source.iterdir():
        if file.is_file():
            try:
                os.link(file, part / file.name)
            except OSError:  # a disk without hard links
                shutil.copy2(file, part / file.name)
    shutil.copy2(key, part / key.name)
    part.rename(kept / name)


def before_database(store: Store, user_id: int, new_size: int) -> None:
    """A backup that suddenly shrinks to less than half is probably a WhatsApp that started over."""
    with contextlib.suppress(FileNotFoundError):
        old = (_databases(store, user_id) / Path(DATABASE).name).stat().st_size
        if new_size < old / 2:
            keep(store, user_id)


def before_key(store: Store, user_id: int, new_key: str) -> None:
    """The stored backup opens only with the key it was made with."""
    last = store.run_summary(user_id)["last_run"]
    path = store.key_path(user_id)
    if last and last["status"] == "ok" and path.is_file():
        if path.read_text(encoding="ascii") != re.sub(r"[\s-]", "", new_key).lower():
            keep(store, user_id)


def _folder(store: Store, user_id: int, version: str) -> Path | None:
    """Where the databases of this version are. The current one is ""."""
    if not version:
        return _databases(store, user_id)
    folder = _kept(store, user_id) / version
    return folder if _VERSION_RE.fullmatch(version) and folder.is_dir() else None


def key(store: Store, user_id: int, version: str = "") -> str | None:
    folder = _folder(store, user_id, version)
    if folder is None:
        return None
    path = store.key_path(user_id)
    if version:
        path = folder / path.name
    return path.read_text(encoding="ascii") if path.is_file() else None


def versions(store: Store, user_id: int) -> list[dict]:
    """The current backup first, then the ones kept aside, newest first."""
    kept = _kept(store, user_id)
    names = [d.name for d in kept.iterdir()] if kept.is_dir() else []
    found = []
    for name in ["", *sorted(filter(_VERSION_RE.fullmatch, names), reverse=True)]:
        folder = _folder(store, user_id, name)
        database = folder / Path(DATABASE).name if folder else None
        if database and database.is_file():
            stat = database.stat()
            found.append({"id": name, "size": stat.st_size, "mtime_ms": stat.st_mtime_ns // 10**6})
    return found


def files(store: Store, user_id: int, version: str) -> list[dict] | None:
    """Everything to put in WhatsApp's folder. The database is last."""
    from wab_archiver.increment_merger import filter_active_increments

    folder = _folder(store, user_id, version)
    database = folder / Path(DATABASE).name if folder else None
    if folder is None or database is None or not database.is_file():
        return None
    found = []
    for path, (size, mtime_ms) in store.received(user_id).items():
        if path.startswith(("Media/", "Backups/")):
            with contextlib.suppress(uploads.UploadError, OSError):
                if uploads.resolve(store.phone_dir(user_id), path).stat().st_size == size:
                    found.append({"path": path, "size": size, "mtime_ms": mtime_ms})
    increments = [p.name for p in folder.glob("msgstore-increment*.crypt15")]
    for name in [*filter_active_increments(increments, database.name), database.name]:
        stat = (folder / name).stat()
        found.append(
            {
                "path": f"Databases/{name}",
                "size": stat.st_size,
                "mtime_ms": stat.st_mtime_ns // 10**6,
            }
        )
    return found


def locate(store: Store, user_id: int, version: str, path: str) -> Path | None:
    """The stored file behind a path from `files`."""
    top, _, name = path.partition("/")
    if top == "Databases":
        folder = _folder(store, user_id, version)
        if folder is None or "/" in name or not name.endswith(".crypt15"):
            return None
        try:
            uploads.resolve(store.phone_dir(user_id), path)  # the same rules for names
        except uploads.UploadError:
            return None
        found = folder / name
    elif top in ("Media", "Backups"):
        try:
            found = uploads.resolve(store.phone_dir(user_id), path)
        except uploads.UploadError:
            return None
    else:
        return None
    return found if found.is_file() else None
