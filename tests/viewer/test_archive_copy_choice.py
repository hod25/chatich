"""A message shows one stored copy of its file: the one in its own chat folder."""

from __future__ import annotations

import sqlite3

from wab_viewer.queries.sql_builder import _build_android_archive_copies_join


def test_same_file_name_in_two_chats():
    """Each message gets its own chat's copy, and is not repeated for every copy."""
    conn = sqlite3.connect(":memory:")
    conn.executescript(
        """
        ATTACH ':memory:' AS arch;
        CREATE TABLE message (_id INTEGER PRIMARY KEY, chat_row_id INTEGER);
        CREATE TABLE message_media (message_row_id INTEGER, file_path TEXT);
        CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER);
        CREATE TABLE jid (_id INTEGER PRIMARY KEY, user TEXT);
        CREATE TABLE _jid_map_resolved (lid_row_id INTEGER, jid_row_id INTEGER);
        CREATE TABLE arch.groups (chat_row_id TEXT, folder TEXT);
        CREATE TABLE arch.contacts (number TEXT, folder TEXT);
        CREATE TABLE arch.archive_copies (original_path TEXT, archive_path TEXT);
        INSERT INTO jid VALUES (1, 'g'), (2, '555');
        INSERT INTO chat VALUES (1, 1), (2, 2);
        INSERT INTO message VALUES (10, 1), (20, 2);
        INSERT INTO message_media VALUES (10, 'Media/a.jpg'), (20, 'Media/a.jpg');
        INSERT INTO arch.groups VALUES ('1', 'Family');
        INSERT INTO arch.contacts VALUES ('555', 'Dana');
        INSERT INTO arch.archive_copies VALUES
            ('Media/a.jpg', 'Groups/Family/a.jpg'), ('Media/a.jpg', 'Contacts/Dana/a.jpg');
        """
    )
    rows = conn.execute(
        "SELECT m._id, ac.archive_path FROM message m "
        "LEFT JOIN message_media mm ON mm.message_row_id = m._id "
        + _build_android_archive_copies_join("mm.file_path")
        + " ORDER BY m._id"
    ).fetchall()
    conn.close()
    assert rows == [(10, "Groups/Family/a.jpg"), (20, "Contacts/Dana/a.jpg")]
