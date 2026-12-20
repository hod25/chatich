"""The large pages the phone downloads to keep its own copy. All data is invented."""

from __future__ import annotations

import gzip
import json

import pytest
from tests.conftest import make_android_db, make_archive_db, seed_android_db
from tests.viewer.conftest import _seed_android_db_large, seed_android_db_with_media
from wab_viewer import main as viewer


def _client(tmp_path, seed):
    wa_conn = make_android_db(tmp_path / "msgstore.db")
    archive_conn = make_archive_db(tmp_path / ".wa_media_archiver.db")
    seed(wa_conn, archive_conn)
    wa_conn.close()
    archive_conn.close()
    app = viewer.create_app(tmp_path, rescan=False)
    app.config["TESTING"] = True
    return app.test_client()


@pytest.fixture
def media(tmp_path):
    def seed(wa_conn, archive_conn):
        seed_android_db(wa_conn, archive_conn)
        seed_android_db_with_media(wa_conn, archive_conn, tmp_path)

    with _client(tmp_path, seed) as client:
        yield client


def _page(client, **query):
    res = client.get("/api/offline/messages", query_string=query)
    assert res.status_code == 200
    return res.get_json()


def test_the_page_matches_what_the_app_shows_and_names_the_phone_file(media):
    query = {"chat_id": "123456789", "chat_type": "contact"}
    page = _page(media, **query)
    shown = media.get("/api/messages", query_string={**query, "before": 9999999999999}).get_json()
    assert [m["msg_id"] for m in page["messages"]] == [m["msg_id"] for m in reversed(shown)]
    assert page["messages"] == list(reversed(shown))
    assert page["files"] == {"Alice (00123456789)/photo.jpg": "Media/Images/photo.jpg"}


def test_a_whole_chat_comes_in_order_page_after_page(tmp_path):
    with _client(tmp_path, lambda wa, _arch: _seed_android_db_large(wa)) as client:
        query = {"chat_id": "111111111", "chat_type": "contact", "limit": 20}
        seen: list[int] = []
        after = 0
        while True:
            got = _page(client, **query, after=after)["messages"]
            fresh = [m for m in got if m["msg_id"] not in seen]
            seen += [m["msg_id"] for m in fresh]
            if len(got) < 20 or not fresh:
                break
            after = got[-1]["timestamp_ms"]
        assert seen == list(range(100, 150))


def test_the_page_is_compressed_when_asked(media):
    query = {"chat_id": "123456789", "chat_type": "contact"}
    res = media.get(
        "/api/offline/messages", query_string=query, headers={"Accept-Encoding": "gzip"}
    )
    assert res.headers["Content-Encoding"] == "gzip"
    assert json.loads(gzip.decompress(res.data)) == _page(media, **query)


def test_an_unknown_chat_is_empty(media):
    assert _page(media, chat_id="999", chat_type="contact") == {"messages": [], "files": {}}
