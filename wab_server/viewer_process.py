"""Runs one user's viewer. Started by `workers.Workers`, never by hand.

Every user gets a separate process: the viewer keeps module-level caches, so sharing one process
could show one user's data to another.
"""

from __future__ import annotations

import hmac
import os
import sys
import threading
from pathlib import Path

TOKEN_HEADER = "X-Wab-Viewer-Token"


class RequireToken:
    """Reject requests that did not come through the server, such as from another local program."""

    def __init__(self, wsgi_app, token: str):
        self.wsgi_app = wsgi_app
        self.token = token

    def __call__(self, environ, start_response):
        given = environ.get("HTTP_X_WAB_VIEWER_TOKEN", "")
        if not hmac.compare_digest(given.encode("latin-1"), self.token.encode()):
            start_response("403 Forbidden", [("Content-Type", "text/plain")])
            return [b"Forbidden"]
        return self.wsgi_app(environ, start_response)


def _exit_with_parent() -> None:
    sys.stdin.read()  # returns when the server closes the pipe or dies
    os._exit(0)


def main() -> None:
    from wab_viewer.main import create_app
    from werkzeug.serving import make_server

    token = sys.stdin.readline().strip()
    app = create_app(Path(sys.argv[1]))
    app.config["HIDE_OUTPUT_ROOT"] = True  # users have no use for paths on the server
    app.wsgi_app = RequireToken(app.wsgi_app, token)
    server = make_server("127.0.0.1", 0, app, threaded=True)
    print(f"WAB-PORT {server.server_port}", flush=True)
    threading.Thread(target=_exit_with_parent, daemon=True).start()
    # Prepares what the first request would otherwise wait for.
    threading.Thread(target=app.extensions["viewer"].get_wa, daemon=True).start()
    server.serve_forever()


if __name__ == "__main__":
    main()
