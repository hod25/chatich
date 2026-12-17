"""Runs the archiver for one user. The backup key arrives on stdin, not on the command line."""

from __future__ import annotations

import sys


def main() -> None:
    from wab_archiver.main import main as archiver_main

    wa_root, output, contacts = sys.argv[1:4]
    key = sys.stdin.readline().strip()
    sys.argv = ["wab-archiver", "archive", "--wa-root", wa_root, "--e2e-key", key]
    sys.argv += ["--output", output, "--preserve-deleted"]
    if contacts:
        sys.argv += ["--contacts", contacts]
    archiver_main()


if __name__ == "__main__":
    main()
