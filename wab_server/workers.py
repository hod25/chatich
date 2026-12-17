"""Starts and stops the per-user viewer and archiver processes."""

from __future__ import annotations

import contextlib
import os
import secrets
import shutil
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from pathlib import Path

from . import uploads
from .store import Store

VIEWER_IDLE_SECONDS = 15 * 60
VIEWER_START_SECONDS = 180


class ViewerUnavailable(RuntimeError):
    """`reason` is 'no_backup', 'archiving' or 'failed'."""

    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


@dataclass
class _Viewer:
    process: subprocess.Popen
    port: int
    token: str
    last_used: float


def _child_env() -> dict[str, str]:
    # WAB_* could point the archiver at another config file.
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("WAB_")}
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONPATH"] = str(Path(__file__).resolve().parents[1])
    return env


class Workers:
    def __init__(self, store: Store):
        self.store = store
        self._viewers: dict[int, _Viewer] = {}
        self._user_locks: dict[int, threading.Lock] = {}
        self._archiving: set[int] = set()
        # Users whose archive is being rewritten, so that no viewer may have it open.
        self._replacing: set[int] = set()
        self._guard = threading.Lock()
        self._one_archive = threading.Lock()  # memory: never archive two backups at once
        threading.Thread(target=self._stop_idle_viewers, daemon=True).start()
        threading.Thread(target=self._finish_deleting, daemon=True).start()

    def _user_lock(self, user_id: int) -> threading.Lock:
        with self._guard:
            return self._user_locks.setdefault(user_id, threading.Lock())

    def _finish_deleting(self) -> None:
        """Erase what is left of users that were deleted just before the server stopped."""
        for folder in self.store.user_dir(0).parent.glob("deleted-*"):
            shutil.rmtree(folder, ignore_errors=True)

    # -- viewer ----------------------------------------------------------------

    def viewer(self, user_id: int) -> tuple[int, str]:
        """Return (port, token) of the user's running viewer, starting it if needed."""
        if user_id in self._replacing:
            raise ViewerUnavailable("archiving")
        with self._user_lock(user_id):
            if user_id in self._replacing:
                raise ViewerUnavailable("archiving")
            viewer = self._viewers.get(user_id)
            if viewer is None or viewer.process.poll() is not None:
                viewer = self._start_viewer(user_id)
                self._viewers[user_id] = viewer
            viewer.last_used = time.monotonic()
            return viewer.port, viewer.token

    def _start_viewer(self, user_id: int) -> _Viewer:
        archive = self.store.archive_dir(user_id)
        if not (archive / ".wa_media_archiver.db").is_file():
            raise ViewerUnavailable("no_backup")
        token = secrets.token_urlsafe(32)
        log_path = self.store.user_dir(user_id) / "viewer.log"
        with open(log_path, "wb") as log:
            process = subprocess.Popen(
                [sys.executable, "-P", "-m", "wab_server.viewer_process", str(archive)],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=log,
                text=True,
                encoding="utf-8",
                env=_child_env(),
            )
        assert process.stdin and process.stdout
        output = process.stdout
        killer = threading.Timer(VIEWER_START_SECONDS, process.kill)
        killer.start()
        port = None
        try:
            process.stdin.write(token + "\n")
            process.stdin.flush()
            for line in output:
                if line.startswith("WAB-PORT "):
                    port = int(line.split()[1])
                    break
        except OSError:
            pass
        finally:
            killer.cancel()
        if port is None:
            process.kill()
            process.wait()
            raise ViewerUnavailable("failed")
        # Keep reading, or the viewer would block once the pipe is full.
        threading.Thread(target=lambda: [None for _ in output], daemon=True).start()
        return _Viewer(process, port, token, time.monotonic())

    def _stop_viewer_locked(self, user_id: int) -> None:
        viewer = self._viewers.pop(user_id, None)
        if viewer is not None:
            viewer.process.kill()
            viewer.process.wait()
            if viewer.process.stdin:
                viewer.process.stdin.close()

    def _stop_idle_viewers(self) -> None:
        while True:
            time.sleep(60)
            for user_id, viewer in list(self._viewers.items()):
                if time.monotonic() - viewer.last_used > VIEWER_IDLE_SECONDS:
                    with self._user_lock(user_id):
                        current = self._viewers.get(user_id)
                        if (
                            current is viewer
                            and time.monotonic() - viewer.last_used > VIEWER_IDLE_SECONDS
                        ):
                            self._stop_viewer_locked(user_id)

    def stop_all(self) -> None:
        for user_id in list(self._viewers):
            with self._user_lock(user_id):
                self._stop_viewer_locked(user_id)

    # -- archiver --------------------------------------------------------------

    def is_archiving(self, user_id: int) -> bool:
        with self._guard:
            return user_id in self._archiving

    def start_archive(self, user_id: int) -> bool:
        """Archive the uploaded backup in the background. False if that is already happening."""
        with self._guard:
            if user_id in self._archiving:
                return False
            self._archiving.add(user_id)
        try:
            run_id = self.store.start_run(user_id)
            threading.Thread(target=self._archive, args=(user_id, run_id), daemon=True).start()
        except BaseException:
            with self._guard:
                self._archiving.discard(user_id)
            raise
        return True

    def remove_user(self, user_id: int) -> bool:
        """Delete a user and all their files. False if a backup is being processed."""
        with self._guard:
            if user_id in self._archiving:
                return False
            self._archiving.add(user_id)  # so that no backup starts meanwhile
        try:
            with self._user_lock(user_id):
                self._stop_viewer_locked(user_id)
                trash = self.store.delete_user(user_id)
        finally:
            with self._guard:
                self._archiving.discard(user_id)
        if trash is not None:
            threading.Thread(target=shutil.rmtree, args=(trash, True), daemon=True).start()
        return True

    def _archive(self, user_id: int, run_id: int) -> None:
        ok, detail = False, "archive_failed"
        try:
            with self._one_archive:
                with self._user_lock(user_id):
                    self._replacing.add(user_id)
                    self._stop_viewer_locked(user_id)
                try:
                    ok, detail = self._run_archiver(user_id)
                finally:
                    self._replacing.discard(user_id)
                if ok:
                    # The chats can be viewed again while this runs.
                    uploads.share_with_archive(
                        self.store.phone_dir(user_id), self.store.archive_dir(user_id)
                    )
        finally:
            try:
                self.store.finish_run(run_id, ok, detail)
            finally:
                with self._guard:
                    self._archiving.discard(user_id)
        if ok:
            # The first start after a backup is the slow one, so it happens before anyone waits.
            with contextlib.suppress(ViewerUnavailable):
                self.viewer(user_id)

    def _run_archiver(self, user_id: int) -> tuple[bool, str]:
        phone = self.store.phone_dir(user_id)
        archive = self.store.archive_dir(user_id)
        archive.mkdir(parents=True, exist_ok=True, mode=0o700)
        (phone / "WhatsApp" / "Media").mkdir(parents=True, exist_ok=True)
        contacts = phone / "contacts.csv"
        key = self.store.key_path(user_id).read_text(encoding="ascii")
        log_path = self.store.user_dir(user_id) / "archive.log"
        with open(log_path, "wb") as log:
            result = subprocess.run(
                [
                    sys.executable,
                    "-P",  # do not import from the working folder
                    "-m",
                    "wab_server.archive_process",
                    str(phone / "WhatsApp"),
                    str(archive),
                    str(contacts) if contacts.is_file() else "",
                ],
                input=key + "\n",
                stdout=log,
                stderr=subprocess.STDOUT,
                text=True,
                cwd=self.store.user_dir(user_id),
                env=_child_env(),
            )
        if result.returncode == 0:
            if (phone / "Avatars").is_dir():
                shutil.copytree(phone / "Avatars", archive / "Avatars", dirs_exist_ok=True)
            return True, ""
        if "Decryption failed" in log_path.read_text(encoding="utf-8", errors="replace"):
            return False, "wrong_key_or_damaged"
        return False, "archive_failed"
