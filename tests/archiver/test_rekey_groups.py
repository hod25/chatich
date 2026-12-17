"""Groups stay linked to their chat when WhatsApp starts over and chat row ids restart."""

from __future__ import annotations

import logging
import sqlite3

from wab_archiver import archive_db

LOG = logging.getLogger("test")


def _msgstore(chats):
    conn = sqlite3.connect(":memory:")
    conn.execute("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT)")
    conn.execute("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT)")
    for row_id, jid, subject in chats:
        conn.execute("INSERT INTO jid VALUES (?, ?)", (row_id, jid))
        conn.execute("INSERT INTO chat VALUES (?, ?, ?)", (row_id, row_id, subject))
    return conn.cursor()


def _groups(conn):
    return {r[0]: r[1] for r in conn.execute("SELECT subject, chat_row_id FROM groups")}


OLD = [(1, "1@g.us", "One"), (2, "2@g.us", "Two"), (3, "55@s.whatsapp.net", None)]
NEW = [(1, "55@s.whatsapp.net", None), (2, "1@g.us", "One"), (3, "9@g.us", "Nine")]


def test_group_ids_follow_the_jid(tmp_path):
    """Swapped ids are re-linked, and a group that is gone never takes another chat's id."""
    conn = archive_db.open_archive_db(str(tmp_path))
    archive_db.save_groups_to_db(
        conn, {"1": {"folder": "One", "subject": "One"}, "2": {"folder": "Two", "subject": "Two"}}
    )
    assert archive_db.rekey_groups(conn, _msgstore(OLD), None, LOG) == 0
    assert archive_db.rekey_groups(conn, _msgstore(NEW), None, LOG) == 2
    groups = _groups(conn)
    assert groups["One"] == "2"
    assert int(groups["Two"]) >= 10**12
    # Stable on the next run, and back to the real id once the group returns.
    assert archive_db.rekey_groups(conn, _msgstore(NEW), None, LOG) == 0
    archive_db.rekey_groups(conn, _msgstore([*NEW, (4, "2@g.us", "Two")]), None, LOG)
    assert _groups(conn) == {"One": "2", "Two": "4"}
    conn.close()


def test_archive_without_jids_is_matched_by_name(tmp_path):
    """Archives written before JIDs were stored fall back to a unique group name."""
    conn = archive_db.open_archive_db(str(tmp_path))
    archive_db.save_groups_to_db(conn, {"1": {"folder": "One", "subject": "One"}})
    archive_db.rekey_groups(conn, _msgstore(NEW), None, LOG)
    assert _groups(conn) == {"One": "2"}
    conn.close()


def test_preserved_messages_move_with_their_group(tmp_path):
    """Kept messages follow their group, also when two groups trade ids."""
    path = tmp_path / "preserved.db"
    with sqlite3.connect(path) as pres:
        pres.execute("CREATE TABLE preserved_messages (chat_id TEXT, chat_jid TEXT)")
        pres.executemany(
            "INSERT INTO preserved_messages VALUES (?, ?)", [("1", "1@g.us"), ("2", "2@g.us")]
        )
    pres.close()
    conn = archive_db.open_archive_db(str(tmp_path))
    swapped = _msgstore([(1, "2@g.us", "Two"), (2, "1@g.us", "One")])
    archive_db.rekey_groups(conn, swapped, str(path), LOG)
    conn.close()
    pres = sqlite3.connect(path)
    assert set(pres.execute("SELECT chat_id, chat_jid FROM preserved_messages")) == {
        ("2", "1@g.us"),
        ("1", "2@g.us"),
    }
    pres.close()
