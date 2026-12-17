"""Command line: `wab-server add-user DATA USER` and `wab-server run DATA`."""

from __future__ import annotations

import argparse
import getpass
import sys
from pathlib import Path


def _read_password() -> str:
    if not sys.stdin.isatty():
        return sys.stdin.readline().rstrip("\r\n")
    password = getpass.getpass("Password: ")
    if getpass.getpass("Again: ") != password:
        sys.exit("The passwords do not match. Nothing was changed.")
    return password


def main() -> None:
    parser = argparse.ArgumentParser(prog="wab-server", description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    add = commands.add_parser("add-user", help="add a user, or change a user's password")
    add.add_argument("data", type=Path, help="server data folder")
    add.add_argument("username")
    run = commands.add_parser("run", help="start the server")
    run.add_argument("data", type=Path, help="server data folder")
    run.add_argument(
        "--host", default="127.0.0.1", help="address to listen on (default: %(default)s)"
    )
    run.add_argument("--port", type=int, default=5080, help="(default: %(default)s)")
    run.add_argument(
        "--https-port",
        type=int,
        help="also listen here with HTTPS, so that phones can connect by scanning a code",
    )
    run.add_argument(
        "--public-https-port",
        type=int,
        help="where phones reach --https-port, if another port is forwarded to it",
    )
    args = parser.parse_args()

    if args.command == "add-user":
        from .store import Store

        try:
            Store(args.data).set_password(args.username.lower(), _read_password())
        except ValueError as e:
            sys.exit(str(e))
        print(f"User '{args.username.lower()}' is ready.")
        return

    from werkzeug.serving import make_server

    from .app import create_app

    app = create_app(args.data)
    if args.https_port is not None:
        from . import tls

        tls.serve(app, args.data, args.host, args.https_port, args.public_https_port)
        print(f"[wab_server] https://{args.host}:{args.https_port} for phones", flush=True)
    server = make_server(args.host, args.port, app, threaded=True)
    print(f"[wab_server] http://{args.host}:{args.port}  (Ctrl+C to stop)", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        app.extensions["wab_workers"].stop_all()


if __name__ == "__main__":
    main()
