"""The JID lookup tables are worked out once, however many threads open a connection."""

import sqlite3
import threading
from pathlib import Path

from wab_viewer import context as context_module
from wab_viewer.db_cache import (
    dump_temp_tables,
    load_temp_tables,
    lookup_stamp,
    read_lookup,
    write_lookup,
)


def test_round_trip():
    a, b = sqlite3.connect(":memory:"), sqlite3.connect(":memory:")
    a.execute("CREATE TEMP TABLE IF NOT EXISTS pairs (x INTEGER PRIMARY KEY, y TEXT)")
    a.execute("CREATE TEMP TABLE empty (x INTEGER)")
    a.executemany("INSERT INTO pairs VALUES (?, ?)", [(1, "a"), (2, None)])
    load_temp_tables(b, dump_temp_tables(a))
    assert b.execute("SELECT * FROM temp.pairs").fetchall() == [(1, "a"), (2, None)]
    assert dump_temp_tables(b) == dump_temp_tables(a)
    assert not b.in_transaction


def _context(tmp_path: Path, monkeypatch):
    calls = []

    def resolve(conn, _archive):
        calls.append(1)
        conn.execute("CREATE TEMP TABLE _jid_map_resolved (lid_row_id INTEGER, jid_row_id INTEGER)")
        conn.execute("INSERT INTO _jid_map_resolved VALUES (2, 1)")

    monkeypatch.setattr(context_module, "_ensure_jid_map_resolved", resolve)
    ctx = object.__new__(context_module.ViewerContext)
    ctx.wa_local = threading.local()
    ctx.resolved_lock = threading.Lock()
    ctx.resolved_tables = None
    ctx.contacts_generation = 0
    ctx.source_type = "android"
    ctx.wa_db_path = str(tmp_path / "msgstore.db")
    ctx.archive_db_path = tmp_path / "archive.db"
    setattr(ctx, "get_archive", lambda: None)  # noqa: B010
    ctx.get_cache = lambda: sqlite3.connect(tmp_path / "cache.db")
    sqlite3.connect(ctx.wa_db_path).execute("CREATE TABLE message (x)")
    archive = sqlite3.connect(ctx.archive_db_path)
    archive.execute("CREATE TABLE contacts (number TEXT, folder TEXT, display_name TEXT)")
    archive.commit()
    return ctx, calls


def test_built_once_and_again_when_contacts_change(tmp_path, monkeypatch):
    ctx, calls = _context(tmp_path, monkeypatch)
    seen = []

    def request():
        seen.append(ctx.get_wa().execute("SELECT * FROM _jid_map_resolved").fetchone()[0])

    def burst():
        threads = [threading.Thread(target=request) for _ in range(6)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()

    burst()
    assert seen == [2] * 6 and len(calls) == 1
    archive = sqlite3.connect(ctx.archive_db_path)
    archive.execute("INSERT INTO contacts VALUES ('1', 'f', 'n')")
    archive.commit()
    ctx.contacts_generation += 1
    burst()
    assert seen == [2] * 12 and len(calls) == 2


def test_next_start_reuses_stored_tables(tmp_path, monkeypatch):
    ctx, calls = _context(tmp_path, monkeypatch)
    ctx.get_wa()
    ctx.wa_local = threading.local()
    ctx.resolved_tables = None
    assert ctx.get_wa().execute("SELECT * FROM _jid_map_resolved").fetchone()[0] == 2
    assert len(calls) == 1


def test_lookup_of_another_backup_is_not_used(tmp_path):
    cache = sqlite3.connect(":memory:")
    source = tmp_path / "msgstore.db"
    source.write_bytes(b"a")
    stamp = lookup_stamp(str(source), cache)
    assert read_lookup(cache, stamp) is None
    write_lookup(cache, stamp, [("t", "CREATE TABLE t (x)", [(1,)])])
    assert read_lookup(cache, stamp) == [("t", "CREATE TABLE t (x)", [(1,)])]
    source.write_bytes(b"ab")
    assert read_lookup(cache, lookup_stamp(str(source), cache)) is None
