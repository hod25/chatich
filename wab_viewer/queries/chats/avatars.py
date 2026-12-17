"""Chat pictures from the few sources a backup offers.

WhatsApp keeps profile pictures in app-private storage, outside every backup. What is available:
- groups: the picture stored with "changed the group photo" system messages (Android);
- contacts: optional image files named ``<number>.jpg`` in ``<archive>/Avatars/``.
"""

from __future__ import annotations

import re
import sqlite3
from pathlib import Path
from typing import Any

_AVATARS_DIR = "Avatars"


def _contact_avatar_numbers(ctx: Any) -> set[str]:
    """Return the numbers that have a picture file in the archive's Avatars folder."""
    if not ctx.output_root:
        return set()
    folder = Path(ctx.output_root) / _AVATARS_DIR
    return {p.stem for p in folder.glob("*.jpg")} if folder.is_dir() else set()


def _group_photo_row_ids(conn: sqlite3.Connection, ctx: Any) -> dict[str, int]:
    """Map chat row id -> the latest photo-change message that carries a picture."""
    if ctx.source_type != "android":
        return {}
    cols = {r[1] for r in conn.execute("PRAGMA table_info(message_system_photo_change)")}
    if not {"message_row_id", "old_photo", "new_photo"} <= cols:
        return {}
    return {
        str(r[0]): int(r[1])
        for r in conn.execute(
            "SELECT m.chat_row_id, MAX(p.message_row_id) FROM message_system_photo_change p "
            "JOIN message m ON m._id = p.message_row_id "
            "WHERE LENGTH(p.new_photo) > 0 OR LENGTH(p.old_photo) > 0 GROUP BY m.chat_row_id"
        )
    }


def flag_chat_avatars(
    chats: list[dict[str, Any]], conn: sqlite3.Connection | None, ctx: Any
) -> None:
    """Set ``has_avatar`` on every chat."""
    numbers = _contact_avatar_numbers(ctx)
    groups = _group_photo_row_ids(conn, ctx) if conn is not None else {}
    for chat in chats:
        known = groups if chat.get("type") == "group" else numbers
        chat["has_avatar"] = str(chat.get("id")) in known


def get_chat_avatar(ctx: Any, chat_id: str, chat_type: str) -> bytes | None:
    """Return the picture of one chat, or None."""
    if not re.fullmatch(r"\d{1,20}", chat_id):
        return None
    if chat_type != "group":
        if chat_id not in _contact_avatar_numbers(ctx):
            return None
        return (Path(ctx.output_root) / _AVATARS_DIR / f"{chat_id}.jpg").read_bytes()
    conn = ctx.get_wa()
    row_id = _group_photo_row_ids(conn, ctx).get(chat_id) if conn is not None else None
    if conn is None or row_id is None:
        return None
    row = conn.execute(
        "SELECT new_photo, old_photo FROM message_system_photo_change WHERE message_row_id = ?",
        (row_id,),
    ).fetchone()
    return bytes(row[0] or row[1])
