"""The administrator's pages: users, limits, and the server itself."""

from __future__ import annotations

import importlib.metadata
import math
import shutil
import time

from flask import Flask, redirect, render_template, request

from . import pairing
from .store import Store
from .workers import Workers

GB = 1024**3
DEFAULT_MIN_FREE_GB = 2


def size(count: float) -> str:
    for unit in ("B", "KB", "MB"):
        if count < 1000:
            return f"{count:.0f} {unit}"
        count /= 1024
    return f"{count:.1f} GB" if count < 1000 else f"{count / 1024:.2f} TB"


def when(seconds: int | None) -> str:
    return time.strftime("%d/%m/%Y %H:%M", time.localtime(seconds)) if seconds else ""


def min_free_bytes(store: Store) -> int:
    return int(store.setting("min_free_gb", str(DEFAULT_MIN_FREE_GB))) * GB


def version() -> str:
    try:
        return importlib.metadata.version("whatsapp-backup-tools")
    except importlib.metadata.PackageNotFoundError:
        return ""


def _gigabytes(text: str, least: float, most: float = 1_000_000) -> float | None:
    """None if it is not a number in range."""
    try:
        number = float(text.strip().replace(",", "."))
    except ValueError:
        return None
    return number if math.isfinite(number) and least <= number <= most else None


def register(
    app: Flask,
    store: Store,
    workers: Workers,
    codes: pairing.Codes,
    *,
    web_user,
    same_origin,
    tr,
    rejected,
    bad_new_login,
) -> None:
    def page(user_id: int, message: str | None = None, error: str | None = None):
        return render_template(
            "admin.html",
            me=user_id,
            is_admin=True,
            users=store.users(),
            disk=shutil.disk_usage(store.data_dir),
            version=version(),
            tls=app.extensions.get("wab_tls"),
            address=store.setting("address"),
            min_free_gb=store.setting("min_free_gb", str(DEFAULT_MIN_FREE_GB)),
            message=message,
            error=error,
        )

    def guard():
        """(user id, None) for an administrator, otherwise (0, the answer to give)."""
        user_id = web_user()
        if user_id is None:
            return 0, redirect("/server/login")
        if not store.is_admin(user_id):
            return 0, redirect("/server/")
        if request.method == "POST":
            if not same_origin():
                return 0, (page(user_id, error=rejected()), 403)
            request.max_content_length = 64 * 1024
        return user_id, None

    @app.get("/server/admin")
    def admin_page():
        me, refused = guard()
        return refused or page(me)

    @app.post("/server/admin/settings")
    def admin_settings():
        me, refused = guard()
        if refused:
            return refused
        address = request.form.get("address", "").strip()
        # The default port only matters while HTTPS is off; the address itself is what is checked.
        tls = app.extensions.get("wab_tls") or {"port": 5443, "sha256": ""}
        if address and pairing.target("", False, address, tls) is None:
            error = tr(
                "הכתובת לא מתאימה. צריך כתובת כמו 192.168.1.20 או https://chats.example.com.",
                "This address cannot be used. Enter one like 192.168.1.20 "
                "or https://chats.example.com.",
            )
            return page(me, error=error), 400
        free = _gigabytes(request.form.get("min_free_gb", ""), 1)
        if free is None:
            error = tr("המקום הפנוי צריך להיות 1GB לפחות.", "Free space must be at least 1 GB.")
            return page(me, error=error), 400
        store.set_setting("address", address)
        store.set_setting("min_free_gb", str(math.ceil(free)))
        return page(me, message=tr("ההגדרות נשמרו.", "The settings were saved."))

    @app.post("/server/admin/users")
    def admin_add_user():
        me, refused = guard()
        if refused:
            return refused
        username = request.form.get("username", "").strip().lower()
        try:
            added = store.add_user(
                username, request.form.get("password", ""), admin="admin" in request.form
            )
        except ValueError:
            return page(me, error=bad_new_login()), 400
        if added is None:
            error = tr("כבר יש משתמש בשם הזה.", "There is already a user with this name.")
            return page(me, error=error), 409
        return page(me, message=tr("המשתמש נוסף.", "The user was added."))

    @app.post("/server/admin/users/<int:user_id>/<action>")
    def admin_user(user_id: int, action: str):
        me, refused = guard()
        if refused:
            return refused
        user = next((u for u in store.users() if u["id"] == user_id), None)
        if user is None:
            return page(me, error=tr("המשתמש לא נמצא.", "The user was not found.")), 404
        if action == "quota":
            text = request.form.get("quota", "").strip()
            quota = _gigabytes(text, 0.1) if text else None
            if text and quota is None:
                error = tr("המכסה צריכה להיות מספר ב-GB.", "The limit must be a number of GB.")
                return page(me, error=error), 400
            store.set_quota(user_id, int(quota * GB) if quota else None)
            return page(me, message=tr("המכסה נשמרה.", "The limit was saved."))
        if user_id == me:
            # This also keeps at least one administrator on the server.
            error = tr(
                "את החשבון שלך אי אפשר לשנות מכאן.", "You cannot change your own account here."
            )
            return page(me, error=error), 400
        if action == "password":
            try:
                store.set_password(user["username"], request.form.get("password", ""))
            except ValueError:
                return page(me, error=bad_new_login()), 400
            codes.forget(user_id)
            done = tr(
                "הסיסמה הוחלפה, והמשתמש נותק מכל המכשירים.",
                "The password was changed and the user was signed out everywhere.",
            )
        elif action in ("promote", "demote"):
            store.set_admin(user_id, action == "promote")
            done = tr("ההרשאה עודכנה.", "The role was updated.")
        elif action == "disable":
            store.set_disabled(user_id, True)
            codes.forget(user_id)
            done = tr(
                "המשתמש הושבת. הארכיון שלו נשמר.", "The user was disabled. The archive was kept."
            )
        elif action == "enable":
            store.set_disabled(user_id, False)
            done = tr("המשתמש הופעל מחדש.", "The user was enabled.")
        elif action == "delete":
            if not user["disabled"] or request.form.get("confirm", "").strip() != user["username"]:
                error = tr(
                    "לא נמחק. צריך להשבית את המשתמש, ואז להקליד את השם שלו בדיוק.",
                    "Not deleted. Disable the user first, then type the exact user name.",
                )
                return page(me, error=error), 400
            try:
                removed = workers.remove_user(user_id)
            except OSError:
                removed = False
            if not removed:
                error = tr(
                    "לא נמחק, כי קבצים של המשתמש בשימוש עכשיו. נסו שוב עוד כמה דקות.",
                    "Not deleted: files of this user are in use. Try again in a few minutes.",
                )
                return page(me, error=error), 409
            done = tr("המשתמש והארכיון שלו נמחקו.", "The user and the archive were deleted.")
        else:
            return page(me, error=rejected()), 404
        return page(me, message=done)
