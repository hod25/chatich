"""Chat pictures from group photo events and the archive's Avatars folder."""

from __future__ import annotations

import wab_viewer.main as viewer
from tests.conftest import make_android_db, make_archive_db

JPEG = b"\xff\xd8\xff\xe0new"


def test_group_and_contact_avatars(tmp_path):
    """The latest stored group picture and Avatars/<number>.jpg are served; others give 404."""
    conn = make_android_db(tmp_path / "msgstore.db")
    make_archive_db(tmp_path / ".wa_media_archiver.db").close()
    for table, col in (("jid", "server TEXT"), ("chat", "archived INTEGER")):
        cols = {r[1] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}
        if col.split()[0] not in cols:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN {col}")
    conn.execute(
        "CREATE TABLE IF NOT EXISTS message_system_photo_change "
        "(message_row_id INTEGER PRIMARY KEY, new_photo_id TEXT, old_photo BLOB, new_photo BLOB)"
    )
    for n, user, server in ((1, "123-456", "g.us"), (2, "15550002222", "s.whatsapp.net")):
        conn.execute(
            "INSERT INTO jid (_id, user, server, raw_string) VALUES (?, ?, ?, ?)",
            (n, user, server, f"{user}@{server}"),
        )
        conn.execute(
            "INSERT INTO chat (_id, jid_row_id, archived, sort_timestamp) VALUES (?, ?, 1, 1000)",
            (n, n),
        )
    for mid, old, new in ((1, b"\xff\xd8old", None), (2, None, JPEG), (3, None, None)):
        conn.execute(
            "INSERT INTO message (_id, chat_row_id, timestamp, message_type) VALUES (?, 1, ?, 7)",
            (mid, mid),
        )
        conn.execute(
            "INSERT INTO message_system_photo_change VALUES (?, 'x', ?, ?)", (mid, old, new)
        )
    conn.commit()
    conn.close()
    (tmp_path / "Avatars").mkdir()
    (tmp_path / "Avatars" / "15550002222.jpg").write_bytes(b"\xff\xd8contact")

    app = viewer.create_app(tmp_path, rescan=False)
    app.config["TESTING"] = True
    with app.test_client() as client:
        assert {c["id"]: c["has_avatar"] for c in client.get("/api/chats").get_json()} == {
            "1": True,
            "15550002222": True,
        }
        get = lambda cid, kind: client.get(f"/api/chat-avatar?chat_id={cid}&chat_type={kind}")  # noqa: E731
        assert get("1", "group").data == JPEG
        assert get("15550002222", "contact").data == b"\xff\xd8contact"
        assert get("2", "group").status_code == 404
        assert get("../secret", "contact").status_code == 404
