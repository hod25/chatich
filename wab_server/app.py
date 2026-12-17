"""The web application: sign-in, the phone's upload API, and a proxy to the user's own viewer.

Everything this server adds lives under /server/; every other path belongs to the viewer.
"""

from __future__ import annotations

import http.client
import shutil
import threading
import time
from functools import wraps
from pathlib import Path
from urllib.parse import quote, urlsplit

import segno
from flask import Flask, Response, g, jsonify, redirect, render_template, request, send_file

from . import admin, pairing, restore, uploads
from .store import MIN_PASSWORD_LENGTH, SESSION_SECONDS, Store
from .viewer_process import TOKEN_HEADER
from .workers import ViewerUnavailable, Workers

COOKIE = "wab_session"
MAX_FAILED_LOGINS = 10
FAILED_LOGIN_WINDOW = 15 * 60
MAX_JSON_BYTES = 8 * 1024**2
_HOP_BY_HOP = {
    "connection",
    "keep-alive",
    "proxy-authenticate",
    "proxy-authorization",
    "te",
    "trailer",
    "transfer-encoding",
    "upgrade",
}
# A document someone sent in a chat must not be able to run as part of this site.
_ACTIVE_TYPES = {
    "text/html",
    "application/xhtml+xml",
    "image/svg+xml",
    "text/xml",
    "application/xml",
}


def tr(he: str, en: str) -> str:
    """The text in the browser's language: Hebrew if it is preferred over English."""
    # Browsers still send Hebrew as either "he" or the older "iw".
    return he if request.accept_languages.best_match(["he", "iw", "en"], "en") != "en" else en


class LoginThrottle:
    def __init__(self):
        self._failures: dict[str, list[float]] = {}
        self._lock = threading.Lock()

    def blocked(self, address: str) -> bool:
        cutoff = time.monotonic() - FAILED_LOGIN_WINDOW
        with self._lock:
            recent = [t for t in self._failures.get(address, []) if t > cutoff]
            if recent:
                self._failures[address] = recent
            else:
                self._failures.pop(address, None)
            return len(recent) >= MAX_FAILED_LOGINS

    def failed(self, address: str) -> None:
        with self._lock:
            self._failures.setdefault(address, []).append(time.monotonic())


def browser_name(agent: str) -> str:
    """A short name for the list of signed-in devices."""
    browsers = {"Edg": "Edge", "OPR": "Opera", "Firefox": "Firefox", "Chrome": "Chrome"}
    systems = {"Android": "Android", "iPhone": "iPhone", "iPad": "iPad", "Windows": "Windows"}
    systems |= {"Mac OS X": "Mac", "Linux": "Linux"}
    browser = next((name for mark, name in browsers.items() if mark in agent), "")
    if not browser and "Safari" in agent:
        browser = "Safari"
    system = next((name for mark, name in systems.items() if mark in agent), "")
    return " · ".join(filter(None, (browser, system)))


def create_app(data_dir: Path) -> Flask:
    app = Flask(__name__, static_folder=None)
    store = Store(data_dir)
    workers = Workers(store)
    throttle = LoginThrottle()
    codes = pairing.Codes()
    app.jinja_env.filters["size"] = admin.size
    app.jinja_env.filters["when"] = admin.when
    app.add_template_global(tr)
    app.context_processor(lambda: {"min_password": MIN_PASSWORD_LENGTH})
    app.extensions["wab_store"] = store
    app.extensions["wab_workers"] = workers

    def login(username: str, password: str) -> int | None:
        address = request.remote_addr or ""
        if throttle.blocked(address):
            return None
        user_id = store.check_login(username.strip().lower(), password)
        if user_id is None:
            throttle.failed(address)
        return user_id

    def same_origin() -> bool:
        origin = request.headers.get("Origin")
        return bool(origin) and urlsplit(origin).netloc == request.host

    def web_user() -> int | None:
        token = request.cookies.get(COOKIE)
        return store.user_for_token(token, "session") if token else None

    def device_api(view):
        @wraps(view)
        def wrapper(*args, **kwargs):
            scheme, _, token = request.headers.get("Authorization", "").partition(" ")
            user_id = store.user_for_token(token, "device") if scheme == "Bearer" else None
            if user_id is None:
                return jsonify(error="unauthorized"), 401
            g.user_id = user_id
            g.device_token = token
            return view(*args, **kwargs)

        return wrapper

    def json_body() -> dict:
        request.max_content_length = MAX_JSON_BYTES
        body = request.get_json(silent=True)
        return body if isinstance(body, dict) else {}

    @app.after_request
    def security_headers(response: Response) -> Response:
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["X-Frame-Options"] = "SAMEORIGIN"
        # Not "no-referrer": browsers then send "Origin: null" and same_origin() rejects every form.
        response.headers["Referrer-Policy"] = "same-origin"
        if request.path.startswith("/server/"):
            response.headers["Cache-Control"] = "no-store"
        elif response.mimetype in _ACTIVE_TYPES and request.path.startswith("/media/"):
            response.headers["Content-Security-Policy"] = "sandbox"
        return response

    # -- web pages -------------------------------------------------------------

    def rejected() -> str:
        return tr("הבקשה נדחתה. נסו שוב.", "The request was rejected. Try again.")

    def bad_new_login() -> str:
        return tr(
            "שם משתמש: עד 32 תווים, אותיות באנגלית, ספרות, - או _. "
            f"סיסמה: לפחות {MIN_PASSWORD_LENGTH} תווים.",
            "User name: up to 32 characters, a-z, 0-9, - or _. "
            f"Password: at least {MIN_PASSWORD_LENGTH} characters.",
        )

    def signed_in(user_id: int):
        response = redirect("/")
        response.set_cookie(
            COOKIE,
            store.new_token(user_id, "session", browser_name(request.user_agent.string)),
            max_age=SESSION_SECONDS,
            httponly=True,
            samesite="Lax",
            secure=request.is_secure,
        )
        return response

    @app.get("/server/setup")
    def setup_page():
        if store.has_users():
            return redirect("/server/login")
        return render_template("setup.html", error=None)

    @app.post("/server/setup")
    def setup_submit():
        if not same_origin():
            return render_template("setup.html", error=rejected()), 403
        request.max_content_length = 64 * 1024
        if store.has_users():
            return redirect("/server/login")
        password = request.form.get("password", "")
        if password != request.form.get("again", ""):
            error = tr("הסיסמאות לא זהות.", "The passwords do not match.")
            return render_template("setup.html", error=error), 400
        try:
            username = request.form.get("username", "").strip().lower()
            user_id = store.add_user(username, password, first=True)
        except ValueError:
            return render_template("setup.html", error=bad_new_login()), 400
        if user_id is None:
            return redirect("/server/login")
        response = signed_in(user_id)
        response.location = "/server/"
        return response

    @app.get("/server/login")
    def login_page():
        if not store.has_users():
            return redirect("/server/setup")
        return render_template("login.html", error=None)

    @app.post("/server/login")
    def login_submit():
        if not same_origin():
            return render_template("login.html", error=rejected()), 403
        request.max_content_length = 64 * 1024
        user_id = login(request.form.get("username", ""), request.form.get("password", ""))
        if user_id is None:
            error = tr(
                "שם המשתמש או הסיסמה שגויים, או שהיו יותר מדי ניסיונות.",
                "Wrong user name or password, or too many attempts.",
            )
            return render_template("login.html", error=error), 401
        return signed_in(user_id)

    @app.get("/server/")
    def account_page():
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        return account(user_id)

    def save_key(user_id: int, key: str) -> None:
        restore.before_key(store, user_id, key)
        store.set_key(user_id, key)

    def account(
        user_id: int,
        message: str | None = None,
        error: str | None = None,
        shown_key: str | None = None,
    ):
        used, quota = store.storage(user_id)
        return render_template(
            "account.html",
            username=store.username(user_id),
            is_admin=store.is_admin(user_id),
            summary=store.run_summary(user_id),
            runs=store.recent_runs(user_id),
            devices=store.devices(user_id, request.cookies.get(COOKIE)),
            used=used,
            quota=quota,
            has_key=store.key_path(user_id).is_file(),
            shown_key=shown_key,
            message=message,
            error=error,
        )

    @app.post("/server/devices/<int:device_id>/disconnect")
    def device_submit(device_id: int):
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        if not same_origin():
            return account(user_id, error=rejected()), 403
        store.revoke_device(user_id, device_id)
        return account(user_id, message=tr("המכשיר נותק.", "The device was disconnected."))

    @app.post("/server/password")
    def password_submit():
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        if not same_origin():
            return account(user_id, error=rejected()), 403
        request.max_content_length = 64 * 1024
        username = store.username(user_id)
        if login(username, request.form.get("current", "")) != user_id:
            error = tr(
                "הסיסמה הנוכחית שגויה, או שהיו יותר מדי ניסיונות.",
                "Wrong current password, or too many attempts.",
            )
            return account(user_id, error=error), 403
        try:
            store.set_password(username, request.form.get("password", ""))
        except ValueError:
            return account(user_id, error=bad_new_login()), 400
        codes.forget(user_id)
        return signed_in(user_id)

    @app.post("/server/pair")
    def pair_submit():
        """Show a QR code that signs a phone in as this user."""
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        if not same_origin():
            return account(user_id, error=rejected()), 403
        request.max_content_length = 64 * 1024
        tls = app.extensions.get("wab_tls")
        typed = request.form.get("address", "").strip() or store.setting("address")
        found = pairing.target(request.headers["Origin"], request.is_secure, typed, tls)
        if found is None:
            return render_template("pair.html", qr=None, no_tls=tls is None, again=bool(typed))
        server, fingerprint = found
        qr = segno.make(pairing.link(server, fingerprint, codes.new(user_id)), error="l")
        return render_template(
            "pair.html",
            qr=qr.svg_data_uri(scale=6, border=4, light="#fff"),
            server=server,
            minutes=pairing.CODE_SECONDS // 60,
            can_type=tls is not None,
        )

    @app.post("/server/key")
    def key_submit():
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        if not same_origin():
            return account(user_id, error=rejected()), 403
        try:
            save_key(user_id, request.form.get("key", ""))
        except ValueError:
            error = tr(
                "המפתח צריך להכיל בדיוק 64 תווים (0-9, a-f).",
                "The key must be exactly 64 characters (0-9, a-f).",
            )
            return account(user_id, error=error), 400
        return account(user_id, message=tr("המפתח נשמר.", "The key was saved."))

    @app.post("/server/key/show")
    def key_show():
        """WhatsApp asks for the key when restoring, so its owner must be able to read it."""
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login")
        if not same_origin():
            return account(user_id, error=rejected()), 403
        request.max_content_length = 64 * 1024
        if login(store.username(user_id), request.form.get("password", "")) != user_id:
            error = tr(
                "הסיסמה שגויה, או שהיו יותר מדי ניסיונות.", "Wrong password, or too many attempts."
            )
            return account(user_id, error=error), 403
        return account(user_id, shown_key=restore.key(store, user_id))

    @app.post("/server/logout")
    def logout():
        if not same_origin():
            return redirect("/server/")
        token = request.cookies.get(COOKIE)
        if token:
            store.revoke_token(token)
        response = redirect("/server/login")
        response.delete_cookie(COOKIE)
        return response

    admin.register(
        app,
        store,
        workers,
        codes,
        web_user=web_user,
        same_origin=same_origin,
        tr=tr,
        rejected=rejected,
        bad_new_login=bad_new_login,
    )

    # -- phone API -------------------------------------------------------------

    @app.post("/server/api/login")
    def api_login():
        body = json_body()
        username, password = body.get("username"), body.get("password")
        if not isinstance(username, str) or not isinstance(password, str):
            return jsonify(error="bad_request"), 400
        user_id = login(username, password)
        if user_id is None:
            return jsonify(error="bad_login"), 401
        return jsonify(token=store.new_token(user_id, "device", str(body.get("device", ""))))

    @app.post("/server/api/pair")
    def api_pair():
        """Sign a phone in with the code from the QR code."""
        address = request.remote_addr or ""
        code = json_body().get("code")
        if not isinstance(code, str):
            return jsonify(error="bad_request"), 400
        user_id = None if throttle.blocked(address) else codes.use(code)
        if user_id is None:
            throttle.failed(address)
            return jsonify(error="bad_code"), 401
        token = store.new_token(user_id, "device", str(json_body().get("device", "")))
        return jsonify(token=token, username=store.username(user_id))

    @app.post("/server/api/logout")
    @device_api
    def api_logout():
        store.revoke_token(g.device_token)
        return jsonify(ok=True)

    @app.post("/server/api/web-session")
    @device_api
    def api_web_session():
        """Let the phone app open the chats without asking for the password again."""
        token = store.new_app_session(g.user_id, g.device_token)
        return jsonify(cookie=COOKIE, value=token, max_age=SESSION_SECONDS)

    @app.put("/server/api/key")
    @device_api
    def api_key():
        try:
            save_key(g.user_id, str(json_body().get("key", "")))
        except ValueError:
            return jsonify(error="bad_key"), 400
        return jsonify(ok=True)

    @app.get("/server/api/status")
    @device_api
    def api_status():
        return jsonify(
            archiving=workers.is_archiving(g.user_id),
            has_key=store.key_path(g.user_id).is_file(),
            **store.run_summary(g.user_id),
        )

    @app.post("/server/api/missing")
    @device_api
    def api_missing():
        files = json_body().get("files")
        if not isinstance(files, list):
            return jsonify(error="bad_request"), 400
        try:
            found, rejected = uploads.missing(
                store.phone_dir(g.user_id), files, store.received(g.user_id)
            )
            return jsonify(missing=found, rejected=rejected)
        except uploads.UploadError as e:
            return jsonify(error=str(e)), 400

    @app.put("/server/api/file")
    @device_api
    def api_file():
        size = request.content_length
        mtime = request.headers.get("X-Mtime-Ms", "")
        if size is None or not mtime.isascii() or not mtime.isdigit() or len(mtime) > 16:
            return jsonify(error="bad_request"), 400
        if workers.is_archiving(g.user_id):
            return jsonify(error="archiving"), 409
        phone_dir = store.phone_dir(g.user_id)
        phone_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        if shutil.disk_usage(phone_dir).free - size < admin.min_free_bytes(store):
            return jsonify(error="disk_full"), 507
        path = request.args.get("path", "")
        if path == restore.DATABASE:
            restore.before_database(store, g.user_id, size)
        if store.over_quota(g.user_id, path, size):
            return jsonify(error="quota_full"), 507
        try:
            # Only a name that is taken although this path never arrived can be a conflict.
            if (
                not store.was_received(g.user_id, path)
                and uploads.resolve(phone_dir, path).exists()
            ):
                uploads.check_name_is_free(phone_dir, path, store.received(g.user_id))
            uploads.receive(
                phone_dir,
                path,
                request.stream,
                size,
                request.headers.get("X-Sha256"),
                int(mtime),
            )
        except uploads.UploadError as e:
            return jsonify(error=str(e)), 400
        store.record_received(g.user_id, path, size, int(mtime))
        return jsonify(ok=True)

    @app.post("/server/api/finish")
    @device_api
    def api_finish():
        if not (store.phone_dir(g.user_id) / "WhatsApp/Databases/msgstore.db.crypt15").is_file():
            return jsonify(error="no_database"), 400
        if not store.key_path(g.user_id).is_file():
            return jsonify(error="no_key"), 400
        if not workers.start_archive(g.user_id):
            return jsonify(error="archiving"), 409
        return jsonify(ok=True), 202

    @app.post("/server/api/key/show")
    @device_api
    def api_key_show():
        """Needs the password again: the phone's token alone must not give the key away."""
        body = json_body()
        if login(store.username(g.user_id), str(body.get("password", ""))) != g.user_id:
            return jsonify(error="bad_password"), 403
        key = restore.key(store, g.user_id, str(body.get("version", "")))
        return jsonify(key=key) if key else (jsonify(error="no_key"), 404)

    @app.get("/server/api/restore")
    @device_api
    def api_restore():
        return jsonify(versions=restore.versions(store, g.user_id))

    @app.get("/server/api/restore/files")
    @device_api
    def api_restore_files():
        found = restore.files(store, g.user_id, request.args.get("version", ""))
        return jsonify(files=found) if found else (jsonify(error="no_database"), 404)

    @app.get("/server/api/restore/file")
    @device_api
    def api_restore_file():
        version, path = request.args.get("version", ""), request.args.get("path", "")
        found = restore.locate(store, g.user_id, version, path)
        if found is None:
            return jsonify(error="not_found"), 404
        return send_file(found, mimetype="application/octet-stream")

    @app.post("/server/api/restore/dates")
    @device_api
    def api_restore_dates():
        """Restored files get new dates on the phone. Knowing them saves sending it all again."""
        files = json_body().get("files")
        if not isinstance(files, list) or not all(
            isinstance(f, dict)
            and isinstance(f.get("path"), str)
            and type(f.get("size")) is int
            and type(f.get("mtime_ms")) is int
            for f in files
        ):
            return jsonify(error="bad_request"), 400
        store.update_dates(g.user_id, files)
        return jsonify(ok=True)

    # -- everything else: the user's own viewer ----------------------------------

    @app.route("/", defaults={"path": ""}, methods=["GET", "POST"])
    @app.route("/<path:path>", methods=["GET", "POST"])
    def viewer(path: str):
        is_page = request.path == "/"
        user_id = web_user()
        if user_id is None:
            return redirect("/server/login") if is_page else (jsonify(error="unauthorized"), 401)
        if request.method == "POST" and not same_origin():
            return jsonify(error="bad_origin"), 403
        if request.path.startswith("/server/"):
            return jsonify(error="not_found"), 404
        try:
            port, token = workers.viewer(user_id)
        except ViewerUnavailable as e:
            if is_page:
                return render_template("wait.html", reason=e.reason), 503
            return jsonify(error=e.reason), 503
        return _proxy(port, token)

    return app


def _proxy(port: int, token: str) -> Response:
    headers = {
        k: v
        for k, v in request.headers.items()
        if k.lower() not in _HOP_BY_HOP | {"cookie", "authorization", TOKEN_HEADER.lower()}
    }
    headers[TOKEN_HEADER] = token
    # RAW_URI keeps the original encoding; whether it includes the query depends on the WSGI server.
    target = request.environ.get("RAW_URI", quote(request.path)).partition("?")[0]
    if not target.startswith("/") or target.startswith("//"):
        return Response("Bad request", 400)
    if request.query_string:
        target += "?" + request.query_string.decode("latin-1")
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=300)
    try:
        body = request.stream if request.content_length else None
        conn.request(request.method, target, body=body, headers=headers)
        upstream = conn.getresponse()
    except (OSError, http.client.HTTPException):
        conn.close()
        return Response("The viewer is not responding", 502)

    def stream():
        try:
            while chunk := upstream.read1(64 * 1024):
                yield chunk
        finally:
            conn.close()

    drop = _HOP_BY_HOP | {"set-cookie", "server", "date"}
    response = Response(stream(), status=upstream.status)
    response.headers.clear()
    for name, value in upstream.getheaders():
        if name.lower() not in drop:
            response.headers.add(name, value)
    response.call_on_close(conn.close)
    return response
