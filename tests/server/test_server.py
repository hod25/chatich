"""Tests for wab_server. All names, numbers and messages are invented."""

from __future__ import annotations

import base64
import gzip
import hashlib
import http.client
import io
import os
import socket
import sqlite3
import ssl
import time
from urllib.parse import parse_qs, urlsplit

import pytest
from tests.archiver.conftest import _create_synthetic_crypt15
from tests.e2e.test_increment_multi_cycle import GROUND_TRUTH_SCHEMA_SQL
from wab_server import app as server_app
from wab_server import pairing, restore, uploads
from wab_server import tls as tls_server

PASSWORD = "correct horse battery"
KEYS = {"dana": "11" * 32, "yossi": "22" * 32}
ORIGIN = {"Origin": "http://localhost"}


@pytest.fixture
def app(tmp_path):
    app = server_app.create_app(tmp_path / "data")
    for name in KEYS:
        app.extensions["wab_store"].set_password(name, PASSWORD)
    yield app
    app.extensions["wab_workers"].stop_all()


def _web(app, username, password=PASSWORD):
    client = app.test_client()
    res = client.post(
        "/server/login", data={"username": username, "password": password}, headers=ORIGIN
    )
    return client, res


def _device(app, username):
    client = app.test_client()
    res = client.post("/server/api/login", json={"username": username, "password": PASSWORD})
    return client, {"Authorization": f"Bearer {res.json['token']}"}


def _put(client, auth, path, data, mtime_ms=1_700_000_000_000, sha=None):
    headers = {**auth, "X-Mtime-Ms": str(mtime_ms)}
    headers["X-Sha256"] = sha or hashlib.sha256(data).hexdigest()
    return client.put("/server/api/file", query_string={"path": path}, data=data, headers=headers)


def _backup(tmp_path, owner: str, texts: list[str]) -> bytes:
    db = tmp_path / f"{owner}.db"
    db.unlink(missing_ok=True)
    conn = sqlite3.connect(db)
    conn.executescript(GROUND_TRUTH_SCHEMA_SQL)
    conn.execute("ALTER TABLE message_media ADD COLUMN message_url TEXT")
    conn.execute(
        "INSERT INTO jid(_id,user,server,raw_string) "
        "VALUES(1,'972500000001','s.whatsapp.net','972500000001@s.whatsapp.net')"
    )
    conn.execute(
        "INSERT INTO chat(_id,jid_row_id,created_timestamp,group_type,sort_timestamp) VALUES(1,1,0,0,1)"
    )
    for i, text in enumerate(texts, 1):
        conn.execute(
            "INSERT INTO message(_id,chat_row_id,from_me,key_id,sender_jid_row_id,status,timestamp,"
            "message_type,text_data,sort_id) VALUES(?,1,0,?,1,0,?,0,?,?)",
            (i, f"{owner}{i}", 1_700_000_000_000 + i * 1000, text, i),
        )
    conn.execute("UPDATE chat SET last_message_row_id = ?", (len(texts),))
    conn.commit()
    conn.close()
    return _create_synthetic_crypt15(db.read_bytes(), KEYS[owner])


def _wait(client, auth):
    for _ in range(600):
        status = client.get("/server/api/status", headers=auth).json
        if not status["archiving"]:
            return status
        time.sleep(0.1)
    raise AssertionError("archiving did not finish")


def _upload_and_archive(app, tmp_path, owner, texts):
    client, auth = _device(app, owner)
    assert client.put("/server/api/key", json={"key": KEYS[owner]}, headers=auth).status_code == 200
    data = _backup(tmp_path, owner, texts)
    assert _put(client, auth, "Databases/msgstore.db.crypt15", data).status_code == 200
    assert client.post("/server/api/finish", headers=auth).status_code == 202
    return _wait(client, auth)


# -- sign-in -------------------------------------------------------------------


def test_everything_needs_sign_in(app):
    client = app.test_client()
    assert client.get("/").headers["Location"] == "/server/login"
    assert client.get("/server/").headers["Location"] == "/server/login"
    for path in ("/api/chats", "/media/x.jpg", "/static/app.js"):
        assert client.get(path).status_code == 401
    for method, path in (
        ("GET", "status"),
        ("POST", "missing"),
        ("PUT", "file"),
        ("PUT", "key"),
        ("POST", "finish"),
        ("POST", "logout"),
        ("POST", "web-session"),
    ):
        assert client.open(f"/server/api/{path}", method=method).status_code == 401


def test_login_logout(app):
    client, res = _web(app, "dana")
    assert res.status_code == 302
    cookie = res.headers["Set-Cookie"]
    assert "HttpOnly" in cookie and "SameSite=Lax" in cookie
    assert client.get("/server/").status_code == 200
    stolen = client.get_cookie("wab_session").value
    client.post("/server/logout", headers=ORIGIN)
    client.set_cookie("wab_session", stolen)
    assert client.get("/server/").status_code == 302


def test_forms_keep_their_origin(app):
    res = app.test_client().get("/server/login")
    assert res.headers["Referrer-Policy"] == "same-origin"


def test_wrong_password_and_unknown_user(app):
    assert _web(app, "dana", "wrong password")[1].status_code == 401
    assert _web(app, "nobody", PASSWORD)[1].status_code == 401


def test_repeated_failures_block_sign_in(app):
    for _ in range(server_app.MAX_FAILED_LOGINS):
        _web(app, "dana", "wrong password")
    assert _web(app, "dana")[1].status_code == 401


def test_tokens_are_not_interchangeable(app):
    client, _ = _web(app, "dana")
    session = client.get_cookie("wab_session").value
    res = app.test_client().get(
        "/server/api/status", headers={"Authorization": f"Bearer {session}"}
    )
    assert res.status_code == 401
    _, auth = _device(app, "dana")
    other = app.test_client()
    other.set_cookie("wab_session", auth["Authorization"].split()[1])
    assert other.get("/server/").status_code == 302


def test_password_change_signs_out(app):
    client, _ = _web(app, "dana")
    device, auth = _device(app, "dana")
    app.extensions["wab_store"].set_password("dana", "another password")
    assert client.get("/server/").status_code == 302
    assert device.get("/server/api/status", headers=auth).status_code == 401


def test_other_sites_cannot_post(app):
    client, _ = _web(app, "dana")
    for headers in ({}, {"Origin": "https://evil.example"}):
        assert (
            client.post("/server/key", data={"key": "11" * 32}, headers=headers).status_code == 403
        )
        assert client.post("/api/index/clear", headers=headers).status_code == 403


# -- uploads -------------------------------------------------------------------


@pytest.mark.parametrize(
    "path",
    [
        "",
        "Media",
        "../backup.key",
        "Media/../../backup.key",
        "Media//x",
        "Media/./x",
        "/Media/x",
        "Media\\..\\x",
        "Media/C:x",
        "Media/x.jpg:stream",
        "Media/CON.txt",
        "Media/. .",
        "Media/.../x",
        "Media/a\x00b",
        "Other/x",
        "media/x",
        "Avatars/../x.jpg",
        "Avatars/name.jpg",
    ],
)
def test_bad_paths_are_rejected(app, tmp_path, path):
    with pytest.raises(uploads.UploadError):
        uploads.resolve(tmp_path, path)
    client, auth = _device(app, "dana")
    assert _put(client, auth, path, b"x").status_code == 400


def test_upload_then_not_missing(app):
    client, auth = _device(app, "dana")
    path = "Media/WhatsApp Documents/תפריט לשבת.pdf"
    entry = {"path": path, "size": 3, "mtime_ms": 1_700_000_000_123}
    missing = lambda: client.post(  # noqa: E731
        "/server/api/missing", json={"files": [entry]}, headers=auth
    ).json["missing"]
    assert missing() == [path]
    assert _put(client, auth, path, b"abc", entry["mtime_ms"]).status_code == 200
    assert missing() == []
    other, other_auth = _device(app, "yossi")
    res = other.post("/server/api/missing", json={"files": [entry]}, headers=other_auth)
    assert res.json["missing"] == [path]


def test_open_reader_does_not_block_uploads(app):
    client, auth = _device(app, "dana")
    conn = sqlite3.connect(app.extensions["wab_store"].db_path, isolation_level=None)
    conn.execute("BEGIN")
    conn.execute("SELECT * FROM users").fetchone()
    assert _put(client, auth, "Media/a.jpg", b"abc").status_code == 200
    conn.close()


def test_odd_names_do_not_stop_the_backup(app):
    client, auth = _device(app, "dana")
    names = ["Media/WhatsApp Documents/חשבונית.", "Media/WhatsApp Documents/a .", "Media/b?.jpg"]
    files = [{"path": n, "size": 3, "mtime_ms": 5000} for n in names]
    res = client.post("/server/api/missing", json={"files": files}, headers=auth).json
    assert res == {"missing": names[:2], "rejected": names[2:]}
    for name in names[:2]:
        assert _put(client, auth, name, b"abc", 5000).status_code == 200
    res = client.post("/server/api/missing", json={"files": files}, headers=auth).json
    assert res["missing"] == []


@pytest.mark.skipif(os.name != "nt", reason="Windows drops trailing dots")
def test_two_names_never_share_one_file(app):
    client, auth = _device(app, "dana")
    assert _put(client, auth, "Media/a", b"one").status_code == 200
    assert _put(client, auth, "Media/a.", b"two").json["error"] == "name conflict"
    assert _put(client, auth, "Media/a", b"new").status_code == 200


def test_damaged_upload_keeps_previous_file(app, tmp_path):
    client, auth = _device(app, "dana")
    assert _put(client, auth, "Media/a.jpg", b"good").status_code == 200
    assert _put(client, auth, "Media/a.jpg", b"bad!", sha="0" * 64).status_code == 400
    phone = app.extensions["wab_store"].phone_dir(1)
    assert (phone / "WhatsApp/Media/a.jpg").read_bytes() == b"good"
    with pytest.raises(uploads.UploadError):
        uploads.receive(phone, "Media/a.jpg", io.BytesIO(b"cut"), 10, None, 0)
    assert (phone / "WhatsApp/Media/a.jpg").read_bytes() == b"good"
    assert list((phone / ".incoming").iterdir()) == []


def test_media_is_stored_once(app, tmp_path):
    phone, archive = tmp_path / "phone", tmp_path / "archive"
    files = {
        "a.jpg": (b"same", b"same"),
        "b.jpg": (b"sent", b"kept"),  # same size, different content
        "c.jpg": (b"only sent", None),
    }
    (phone / "WhatsApp/Media").mkdir(parents=True)
    archive.mkdir()
    conn = sqlite3.connect(archive / ".wa_media_archiver.db")
    conn.execute("CREATE TABLE archive_copies (original_path TEXT, archive_path TEXT)")
    conn.execute("INSERT INTO archive_copies VALUES ('../../outside', 'a.jpg')")
    for name, (sent, kept) in files.items():
        (phone / "WhatsApp/Media" / name).write_bytes(sent)
        if kept is not None:
            (archive / name).write_bytes(kept)
        conn.execute("INSERT INTO archive_copies VALUES (?, ?)", (f"Media/{name}", name))
    conn.commit()
    conn.close()

    assert uploads.share_with_archive(phone, archive) == 4
    assert uploads.share_with_archive(phone, archive) == 0
    assert (phone / "WhatsApp/Media/a.jpg").samefile(archive / "a.jpg")
    for name, (sent, _kept) in files.items():
        assert (phone / "WhatsApp/Media" / name).read_bytes() == sent
    assert (archive / "b.jpg").read_bytes() == b"kept"

    # A new version from the phone must not reach into the archive.
    uploads.receive(phone, "Media/a.jpg", io.BytesIO(b"new!"), 4, None, 0)
    assert (archive / "a.jpg").read_bytes() == b"same"


def test_finish_needs_database_and_key(app):
    client, auth = _device(app, "dana")
    assert client.post("/server/api/finish", headers=auth).json["error"] == "no_database"
    _put(client, auth, "Databases/msgstore.db.crypt15", b"x")
    assert client.post("/server/api/finish", headers=auth).json["error"] == "no_key"
    assert client.put("/server/api/key", json={"key": "123"}, headers=auth).status_code == 400


# -- whole flow ----------------------------------------------------------------


def test_app_opens_chats_with_contact_picture(app, tmp_path):
    phone, auth = _device(app, "dana")
    assert _put(phone, auth, "Avatars/972500000001.jpg", b"\xff\xd8picture").status_code == 200
    _upload_and_archive(app, tmp_path, "dana", ["שלום"])
    session = phone.post("/server/api/web-session", headers=auth).json
    browser = app.test_client()
    browser.set_cookie(session["cookie"], session["value"])
    assert browser.get("/api/chats").get_json()[0]["has_avatar"] is True
    picture = browser.get(
        "/api/chat-avatar", query_string={"chat_id": "972500000001", "chat_type": "contact"}
    )
    assert picture.data == b"\xff\xd8picture"

    newer = phone.post("/server/api/web-session", headers=auth).json["value"]
    assert browser.get("/api/chats").status_code == 401
    browser.set_cookie(session["cookie"], newer)
    assert browser.get("/api/chats").status_code == 200
    phone.post("/server/api/logout", headers=auth)
    assert browser.get("/api/chats").status_code == 401


def test_two_users_see_only_their_own_messages(app, tmp_path):
    texts = {"dana": ["סוד של דנה"], "yossi": ["סוד של יוסי"]}
    for owner in KEYS:
        assert _upload_and_archive(app, tmp_path, owner, texts[owner])["last_run"]["status"] == "ok"

    for owner, other in (("dana", "yossi"), ("yossi", "dana")):
        client, _ = _web(app, owner)
        page = client.get("/")
        assert page.status_code == 200
        assert "archive" not in page.get_data(as_text=True).split("OUTPUT_ROOT = ")[1].split(";")[0]
        chats = client.get("/api/chats")
        assert chats.status_code == 200
        messages = client.get(
            "/api/messages", query_string={"chat_id": "972500000001", "chat_type": "contact"}
        )
        assert texts[owner][0] in repr(messages.get_json())
        body = repr(chats.get_json()) + repr(messages.get_json())
        assert texts[owner][0] in body
        assert texts[other][0] not in body

    port, _token = app.extensions["wab_workers"].viewer(1)
    conn = http.client.HTTPConnection("127.0.0.1", port)
    conn.request("GET", "/api/chats")
    assert conn.getresponse().status == 403
    conn.close()


def test_chats_stay_open_while_files_are_shared(app, tmp_path, monkeypatch):
    seen = []

    def share(*_):
        status = client.get("/api/chats").status_code
        seen.append((status, app.extensions["wab_workers"].is_archiving(1)))

    client = app.test_client()
    _upload_and_archive(app, tmp_path, "dana", ["שלום"])
    client, _ = _web(app, "dana")
    monkeypatch.setattr(uploads, "share_with_archive", share)
    _upload_and_archive(app, tmp_path, "dana", ["שלום", "חדשה"])
    assert seen == [(200, True)]


def test_second_backup_keeps_deleted_message_and_failure_keeps_archive(app, tmp_path):
    _upload_and_archive(app, tmp_path, "dana", ["ראשונה", "נמחקת"])
    client, _ = _web(app, "dana")
    assert client.get("/api/chats").status_code == 200
    _upload_and_archive(app, tmp_path, "dana", ["ראשונה"])
    phone, auth = _device(app, "dana")
    phone.put("/server/api/key", json={"key": "33" * 32}, headers=auth)
    phone.post("/server/api/finish", headers=auth)
    status = _wait(phone, auth)
    assert status["last_run"]["status"] == "failed"
    assert status["last_run"]["detail"] == "wrong_key_or_damaged"
    assert status["last_success_at"]
    body = client.get(
        "/api/messages", query_string={"chat_id": "972500000001", "chat_type": "contact"}
    ).get_json()
    assert "ראשונה" in repr(body) and "נמחקת" in repr(body)
    user_dir = app.extensions["wab_store"].user_dir(1)
    for log in user_dir.rglob("*.log"):
        assert b"33" * 32 not in log.read_bytes()


# -- first setup and users ------------------------------------------------------


def _new(username, password=PASSWORD, **more):
    return {"username": username, "password": password, **more}


def test_first_visitor_sets_up_the_server_once(tmp_path):
    app = server_app.create_app(tmp_path / "new")
    client = app.test_client()
    assert client.get("/server/login").location == "/server/setup"
    url, good = "/server/setup", _new("Dana", again=PASSWORD)
    assert client.post(url, data=good).status_code == 403  # no Origin
    assert client.post(url, data={**good, "again": "other"}, headers=ORIGIN).status_code == 400
    short = _new("dana", "short", again="short")
    assert client.post(url, data=short, headers=ORIGIN).status_code == 400
    assert not app.extensions["wab_store"].has_users()

    assert client.post(url, data=good, headers=ORIGIN).location == "/server/"
    assert "dana" in client.get("/server/").text

    stranger = app.test_client()
    assert stranger.get(url).location == "/server/login"
    taken = stranger.post(url, data=_new("eve", again=PASSWORD), headers=ORIGIN)
    assert taken.location == "/server/login" and "Set-Cookie" not in taken.headers
    store = app.extensions["wab_store"]
    assert store.add_user("eve", PASSWORD, first=True) is None  # the race, past the page's check
    assert [(u["username"], u["is_admin"]) for u in store.users()] == [("dana", 1)]


def _admin(client, action, headers=ORIGIN, **form):
    return client.post(f"/server/admin/{action}", data=form, headers=headers)


def test_only_an_administrator_manages_and_cannot_take_a_name_over(app):
    admin, _ = _web(app, "dana")
    other, _ = _web(app, "yossi")
    assert "/server/admin" in admin.get("/server/").text
    assert "/server/admin" not in other.get("/server/").text
    assert other.get("/server/admin").location == "/server/"
    assert app.test_client().get("/server/admin").location == "/server/login"
    new = _new("noa")
    for action in ("users", "users/1/disable", "users/1/password", "settings"):
        assert _admin(other, action, **new).location == "/server/"
    assert _admin(admin, "users", headers={}, **new).status_code == 403
    assert _admin(admin, "users", **new).status_code == 200
    assert _admin(admin, "users", **_new("yossi", "another password")).status_code == 409
    assert _web(app, "yossi")[1].status_code == 302  # the old password still works
    noa, _ = _web(app, "noa")
    assert noa.get("/server/admin").location == "/server/"
    assert _admin(admin, "users/3/promote").status_code == 200
    assert noa.get("/server/admin").status_code == 200


def test_an_administrator_cannot_lock_everyone_out(app):
    admin, _ = _web(app, "dana")
    for action in ("disable", "demote", "delete", "password"):
        res = _admin(admin, f"users/1/{action}", confirm="dana", password="x" * 12)
        assert res.status_code == 400
    assert admin.get("/server/admin").status_code == 200


def test_disabling_keeps_the_data_and_deleting_removes_it(app):
    store = app.extensions["wab_store"]
    admin, _ = _web(app, "dana")
    phone, auth = _device(app, "yossi")
    assert _put(phone, auth, "Media/a.jpg", b"a").status_code == 200
    folder = store.user_dir(2)
    assert _admin(admin, "users/2/delete", confirm="yossi").status_code == 400  # not disabled

    assert _admin(admin, "users/2/disable").status_code == 200
    assert phone.get("/server/api/status", headers=auth).status_code == 401
    assert _web(app, "yossi")[1].status_code == 401
    assert (folder / "phone/WhatsApp/Media/a.jpg").read_bytes() == b"a"
    assert _admin(admin, "users/2/enable").status_code == 200
    assert _web(app, "yossi")[1].status_code == 302

    _admin(admin, "users/2/disable")
    assert _admin(admin, "users/2/delete", confirm="dana").status_code == 400
    assert folder.is_dir()
    assert _admin(admin, "users/2/delete", confirm="yossi").status_code == 200
    assert not folder.exists() and store.received(2) == {}
    assert store.add_user("yossi", PASSWORD) == 3  # never the old number, nor its folder


def test_a_user_with_a_backup_in_progress_is_not_deleted(app):
    app.extensions["wab_workers"]._archiving.add(2)
    admin, _ = _web(app, "dana")
    _admin(admin, "users/2/disable")
    assert _admin(admin, "users/2/delete", confirm="yossi").status_code == 409
    assert len(app.extensions["wab_store"].users()) == 2


def test_storage_limit(app):
    admin, _ = _web(app, "dana")
    phone, auth = _device(app, "yossi")
    assert _put(phone, auth, "Media/a.bin", b"x" * 600).status_code == 200
    app.extensions["wab_store"].set_quota(2, 1000)
    res = _put(phone, auth, "Media/b.bin", b"x" * 600)
    assert (res.status_code, res.json) == (507, {"error": "quota_full"})
    # A new version of a file replaces the old one, so only the difference counts.
    assert _put(phone, auth, "Media/a.bin", b"x" * 900, 1_700_000_001_000).status_code == 200
    assert _admin(admin, "users/2/quota", quota="lots").status_code == 400
    assert _admin(admin, "users/2/quota", quota="").status_code == 200
    assert _put(phone, auth, "Media/b.bin", b"x" * 600).status_code == 200


def test_devices_are_listed_and_disconnected_only_by_their_owner(app):
    client, _ = _web(app, "dana")
    other, _ = _web(app, "yossi")
    phone, auth = _device(app, "dana")
    session = phone.post("/server/api/web-session", headers=auth).json
    store = app.extensions["wab_store"]
    devices = store.devices(1, None)
    assert [d["phone"] for d in devices] == [True, False]  # the app's own web session is hidden
    url = f"/server/devices/{devices[0]['id']}/disconnect"
    other.post(url, headers=ORIGIN)
    client.post(url)
    assert phone.get("/server/api/status", headers=auth).status_code == 200
    assert client.post(url, headers=ORIGIN).status_code == 200
    assert phone.get("/server/api/status", headers=auth).status_code == 401
    assert store.user_for_token(session["value"], "session") is None


def test_server_settings(app, monkeypatch):
    app.extensions["wab_tls"] = {"port": 5443, "sha256": "ab" * 32}
    admin, _ = _web(app, "dana")
    for bad in ({"address": "localhost"}, {"min_free_gb": "0"}, {"min_free_gb": "nan"}):
        form = {"address": "", "min_free_gb": "2", **bad}
        assert _admin(admin, "settings", **form).status_code == 400
    res = _admin(admin, "settings", address="192.168.1.20", min_free_gb="999999")
    assert res.status_code == 200
    link = _pair_link(app, admin, monkeypatch, "http://localhost")
    assert link["s"] == ["https://192.168.1.20:5443"]
    phone, auth = _device(app, "dana")
    assert _put(phone, auth, "Media/a.bin", b"x").json == {"error": "disk_full"}


def test_a_server_from_before_roles_keeps_its_first_user_as_administrator(tmp_path):
    (tmp_path / "old").mkdir()
    conn = sqlite3.connect(tmp_path / "old/server.db")
    conn.executescript("""
        CREATE TABLE users (id INTEGER PRIMARY KEY, username TEXT NOT NULL UNIQUE,
                            password_hash TEXT NOT NULL);
        CREATE TABLE tokens (token_hash TEXT PRIMARY KEY, user_id INTEGER NOT NULL, kind TEXT,
                             name TEXT, created_at INTEGER, expires_at INTEGER);
        INSERT INTO users VALUES (1, 'dana', 'x'), (2, 'yossi', 'x');
    """)
    conn.close()
    for _ in range(2):  # also when started again
        users = server_app.create_app(tmp_path / "old").extensions["wab_store"].users()
        found = [(u["username"], u["is_admin"], u["disabled"]) for u in users]
        assert found == [("dana", 1, 0), ("yossi", 0, 0)]


def test_changing_a_password_needs_the_old_one_and_signs_out_the_phone(app):
    client, _ = _web(app, "dana")
    phone, auth = _device(app, "dana")

    def change(current):
        data = {"current": current, "password": "a brand new password"}
        return client.post("/server/password", data=data, headers=ORIGIN).status_code

    assert change("wrong") == 403
    assert phone.get("/server/api/status", headers=auth).status_code == 200
    assert change(PASSWORD) == 302
    assert phone.get("/server/api/status", headers=auth).status_code == 401
    assert client.get("/server/").status_code == 200
    assert _web(app, "dana")[1].status_code == 401


@pytest.mark.parametrize(
    "header,lang", [("he-IL,he;q=0.9,en;q=0.8", "he"), ("iw", "he"), ("en-US", "en"), ("fr", "en")]
)
def test_pages_follow_the_browser_language(app, header, lang):
    page = app.test_client().get("/server/login", headers={"Accept-Language": header}).text
    assert f'<html lang="{lang}"' in page


# -- connecting a phone with a QR code ------------------------------------------


def _pair_link(app, client, monkeypatch, origin="http://192.168.1.20:5080", **form):
    """What the QR code on the page says."""
    seen = []
    real = server_app.segno.make
    monkeypatch.setattr(server_app.segno, "make", lambda t, **k: seen.append(t) or real(t, **k))
    res = client.post("/server/pair", data=form, headers={"Origin": origin}, base_url=origin)
    assert res.status_code == 200
    return parse_qs(urlsplit(seen[0]).query, keep_blank_values=True) if seen else None


def _signed_in_at(app, origin):
    client = app.test_client()
    data = {"username": "dana", "password": PASSWORD}
    client.post("/server/login", data=data, headers={"Origin": origin}, base_url=origin)
    return client


def test_a_phone_signs_in_once_with_the_scanned_code(app, monkeypatch):
    app.extensions["wab_tls"] = {"port": 5443, "sha256": "ab" * 32}
    origin = "http://192.168.1.20:5080"
    link = _pair_link(app, _signed_in_at(app, origin), monkeypatch, origin)
    assert (
        link["s"] == ["https://192.168.1.20:5443"]
        and base64.urlsafe_b64decode(link["f"][0] + "=") == b"\xab" * 32
    )

    phone = app.test_client()
    res = phone.post("/server/api/pair", json={"code": link["c"][0], "device": "phone"})
    assert res.json["username"] == "dana"
    auth = {"Authorization": f"Bearer {res.json['token']}"}
    assert phone.get("/server/api/status", headers=auth).status_code == 200
    again = phone.post("/server/api/pair", json={"code": link["c"][0]})
    assert (again.status_code, again.json) == (401, {"error": "bad_code"})


def test_codes_expire_and_are_replaced(monkeypatch):
    codes = pairing.Codes()
    old, other, new = codes.new(1), codes.new(2), codes.new(1)
    assert (codes.use(old), codes.use(new), codes.use(other)) == (None, 1, 2)
    late = codes.new(1)
    now = time.monotonic()
    monkeypatch.setattr(pairing.time, "monotonic", lambda: now + pairing.CODE_SECONDS + 1)
    assert codes.use(late) is None


def test_the_pairing_page_needs_this_site_and_a_session(app):
    client, _ = _web(app, "dana")
    assert client.post("/server/pair").status_code == 403
    assert app.test_client().post("/server/pair", headers=ORIGIN).location == "/server/login"


TLS = {"port": 5443, "sha256": "ff"}


@pytest.mark.parametrize(
    "origin,direct,typed,tls,expected",
    [
        ("http://192.168.1.20:5080", False, "", TLS, ("https://192.168.1.20:5443", "ff")),
        ("https://192.168.1.20:5443", True, "", TLS, ("https://192.168.1.20:5443", "ff")),
        ("https://chats.example.com", False, "", TLS, ("https://chats.example.com", "")),
        ("https://chats.example.com", False, "", None, ("https://chats.example.com", "")),
        ("http://localhost:5080", False, "", TLS, None),
        ("http://127.0.0.1:5080", False, "", TLS, None),
        (
            "http://localhost:5080",
            False,
            "http://nas.local:5080",
            TLS,
            ("https://nas.local:5443", "ff"),
        ),
        ("http://localhost:5080", False, "a b", TLS, None),
        ("http://localhost:5080", False, "fe80::1", TLS, None),
        ("http://192.168.1.20:5080", False, "", None, None),
        ("http://localhost", False, "https://c.example.com", TLS, ("https://c.example.com", "")),
        ("http://localhost", False, "https://10.0.0.5:5443", TLS, ("https://10.0.0.5:5443", "ff")),
    ],
)
def test_the_code_carries_an_address_the_phone_can_reach(origin, direct, typed, tls, expected):
    assert pairing.target(origin, direct, typed, tls) == expected


def test_https_keeps_its_certificate_and_a_silent_client_blocks_nobody(app, tmp_path):
    data = tmp_path / "data"
    server = tls_server.serve(app, data, "127.0.0.1", 0)
    try:
        fingerprint = app.extensions["wab_tls"]["sha256"]
        assert tls_server.certificate(data)[1] == fingerprint
        context = ssl.create_default_context()
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
        with socket.create_connection(("127.0.0.1", server.port)):  # says nothing
            conn = http.client.HTTPSConnection(
                "127.0.0.1", server.port, timeout=10, context=context
            )
            conn.request("GET", "/server/login")
            assert hashlib.sha256(conn.sock.getpeercert(True) or b"").hexdigest() == fingerprint
            assert conn.getresponse().status == 200
            conn.close()
    finally:
        server.shutdown()
        server.server_close()


# -- restoring ------------------------------------------------------------------

DB = "Databases/msgstore.db.crypt15"


def test_the_key_is_shown_only_for_the_password(app):
    client, _ = _web(app, "dana")
    phone, auth = _device(app, "dana")
    phone.put("/server/api/key", json={"key": KEYS["dana"]}, headers=auth)

    def show(password, headers=ORIGIN):
        return client.post("/server/key/show", data={"password": password}, headers=headers)

    assert show(PASSWORD, {}).status_code == 403
    assert show("wrong").status_code == 403
    assert "<span>1111</span>" not in show("wrong").text
    assert show(PASSWORD).text.count("<span>1111</span>") == 16
    assert f'data-key="{KEYS["dana"]}"' in show(PASSWORD).text
    url = "/server/api/key/show"
    bad = phone.post(url, json={"password": "wrong"}, headers=auth)
    assert (bad.status_code, bad.json) == (403, {"error": "bad_password"})
    assert phone.post(url, json={"password": PASSWORD}, headers=auth).json["key"] == KEYS["dana"]


def test_a_phone_gets_back_what_it_sent_and_nothing_of_others(app):
    phone, auth = _device(app, "dana")
    other, other_auth = _device(app, "yossi")
    sent = {DB: b"database", "Media/WhatsApp Images/תמונה.jpg": b"img", "Backups/a.crypt15": b"b"}
    for path, data in {**sent, "contacts.csv": b"1,a"}.items():
        assert _put(phone, auth, path, data).status_code == 200
    files = phone.get("/server/api/restore/files", headers=auth).json["files"]
    assert files[-1]["path"] == DB  # last, so that nobody restores from half a folder
    got = {}
    for f in files:
        res = phone.get("/server/api/restore/file", query_string={"path": f["path"]}, headers=auth)
        got[f["path"]] = res.data
        assert (len(res.data), f["mtime_ms"]) == (f["size"], 1_700_000_000_000)
    assert got == sent
    assert other.get("/server/api/restore", headers=other_auth).json == {"versions": []}
    assert other.get("/server/api/restore/files", headers=other_auth).status_code == 404
    for path in ("contacts.csv", "../backup.key", "Databases/../../../backup.key", "Media/../x"):
        res = phone.get("/server/api/restore/file", query_string={"path": path}, headers=auth)
        assert res.status_code == 404, path
    for version in ("..", "../kept", "20260101-000000"):
        query = {"path": DB, "version": version}
        res = phone.get("/server/api/restore/file", query_string=query, headers=auth)
        assert res.status_code == 404, version


def test_a_backup_that_shrinks_does_not_erase_the_full_one(app):
    phone, auth = _device(app, "dana")
    phone.put("/server/api/key", json={"key": KEYS["dana"]}, headers=auth)
    _put(phone, auth, DB, b"x" * 1000, 1_700_000_000_000)
    _put(phone, auth, DB, b"y" * 900, 1_700_000_100_000)  # an ordinary change
    assert len(phone.get("/server/api/restore", headers=auth).json["versions"]) == 1
    for _ in range(2):
        _put(phone, auth, DB, b"z" * 10, 1_700_000_200_000)  # WhatsApp started over
    now, kept = phone.get("/server/api/restore", headers=auth).json["versions"]
    assert (now["id"], now["size"], kept["size"]) == ("", 10, 900)
    query = {"path": DB, "version": kept["id"]}
    res = phone.get("/server/api/restore/file", query_string=query, headers=auth)
    assert res.data == b"y" * 900


def test_a_new_key_keeps_the_backup_that_the_old_one_opens(app):
    store = app.extensions["wab_store"]
    phone, auth = _device(app, "dana")
    key = lambda k: phone.put("/server/api/key", json={"key": k}, headers=auth)  # noqa: E731
    key("99" * 32)
    _put(phone, auth, DB, b"x" * 1000)
    key(KEYS["dana"])  # the first one was a typo: no backup was ever opened with it
    assert len(restore.versions(store, 1)) == 1
    store.finish_run(store.start_run(1), True)
    key(KEYS["dana"])
    assert len(restore.versions(store, 1)) == 1
    key("33" * 32)
    _put(phone, auth, DB, b"y" * 1000, 1_700_000_100_000)
    kept = restore.versions(store, 1)[1]["id"]
    assert restore.key(store, 1, kept) == KEYS["dana"] and restore.key(store, 1) == "33" * 32


def test_restored_files_are_not_sent_again(app):
    phone, auth = _device(app, "dana")
    _put(phone, auth, "Media/a.jpg", b"abc")
    new = {"path": "Media/a.jpg", "size": 3, "mtime_ms": 1_800_000_000_000}
    ask = lambda f: phone.post("/server/api/missing", json={"files": [f]}, headers=auth).json  # noqa: E731
    assert ask(new)["missing"] == ["Media/a.jpg"]
    other_size = {**new, "size": 4}
    phone.post("/server/api/restore/dates", json={"files": [new, other_size]}, headers=auth)
    assert ask(new)["missing"] == []
    assert ask(other_size)["missing"] == ["Media/a.jpg"]
    bad = phone.post("/server/api/restore/dates", json={"files": [{}]}, headers=auth)
    assert bad.status_code == 400


def test_the_copy_for_the_phone_holds_only_its_owner_messages(app, tmp_path):
    texts = {"dana": ["סוד של דנה"], "yossi": ["סוד של יוסי"]}
    for owner in KEYS:
        assert _upload_and_archive(app, tmp_path, owner, texts[owner])["last_run"]["status"] == "ok"
    for owner, other in (("dana", "yossi"), ("yossi", "dana")):
        phone, auth = _device(app, owner)
        session = phone.post("/server/api/web-session", headers=auth).json
        browser = app.test_client()
        browser.set_cookie(session["cookie"], session["value"])
        page = browser.get(
            "/api/offline/messages",
            query_string={"chat_id": "972500000001", "chat_type": "contact"},
            headers={"Accept-Encoding": "gzip"},
        )
        assert page.status_code == 200
        body = gzip.decompress(page.data).decode()
        assert texts[owner][0] in body and texts[other][0] not in body
    assert app.test_client().get("/api/offline/messages").status_code == 401
