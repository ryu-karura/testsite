"""fcm-notify Python バックエンド（FastAPI）。仕様: docs/fcm-notify/01-api.md"""
from __future__ import annotations

import json
import logging
import threading
from collections import deque
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path

from fastapi import FastAPI, Request
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse, JSONResponse, PlainTextResponse, RedirectResponse, Response

from .auth import (
    OTP_SESSION_TTL_MS,
    PASSKEY_SESSION_TTL_MS,
    AuthError,
    BasicAuth,
    OtpPasskeyAuth,
)
from .config import load_settings
from .mailer import mask_email
from .push import Push

logging.basicConfig(level=logging.INFO, format="%(message)s")
log = logging.getLogger("fcm-notify")

settings = load_settings()
push = Push(settings)
auth = OtpPasskeyAuth(settings) if not settings.admin_pass else BasicAuth(settings.admin_user, settings.admin_pass)
subscribe_enabled = push.enabled and settings.firebase_web_config is not None and bool(settings.vapid_key)
history: deque[dict] = deque(maxlen=100)
history_lock = threading.Lock()

PUBLIC_DIR = (settings.frontend_dir / "public").resolve()
ADMIN_DIR = (settings.frontend_dir / "admin").resolve()
FIREBASE_SDK = "https://www.gstatic.com/firebasejs/11.0.2"

@asynccontextmanager
async def lifespan(_app: FastAPI):
    if isinstance(auth, OtpPasskeyAuth):
        await run_in_threadpool(auth.on_start)
    log.info("listening on :%d (backend: python, FCM: %s, topic: %s, auth: %s)",
             settings.port, push.mode, settings.fcm_topic, auth.mode)
    yield


app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)


@app.exception_handler(AuthError)
async def auth_error_handler(_request: Request, e: AuthError) -> JSONResponse:
    return JSONResponse({"error": e.message}, status_code=e.status)


def err(status: int, message: str) -> JSONResponse:
    return JSONResponse({"error": message}, status_code=status)


async def read_json(request: Request) -> dict:
    try:
        data = await request.json()
    except (json.JSONDecodeError, UnicodeDecodeError):
        return {}
    return data if isinstance(data, dict) else {}


def otp_auth() -> OtpPasskeyAuth:
    if not isinstance(auth, OtpPasskeyAuth):
        raise AuthError(404, "not found")
    return auth


def set_session(resp: Response, value: str, max_age: int) -> None:
    resp.set_cookie("sid", value, max_age=max_age, path="/", httponly=True,
                    secure=settings.secure_cookie, samesite="strict")


# ---------- 管理側の関門 ----------
class NeedLogin(Exception):
    pass


def current_session(request: Request) -> dict | None:
    """ログイン済みならセッション（Basic のときは空 dict）、未ログインなら None。"""
    if isinstance(auth, BasicAuth):
        return {} if auth.check(request.headers.get("authorization")) else None
    return auth.read_session(request.cookies.get("sid"))


def require_admin(request: Request) -> dict:
    s = current_session(request)
    if s is None:
        raise NeedLogin()
    return s


@app.exception_handler(NeedLogin)
async def need_login_handler(request: Request, _e: NeedLogin) -> Response:
    if isinstance(auth, BasicAuth):
        return PlainTextResponse("Unauthorized", status_code=401, headers={
            "WWW-Authenticate": 'Basic realm="fcm-notify admin", charset="UTF-8"'})
    path = request.url.path
    if request.method == "GET" and not (path.startswith("/api/") or path.startswith("/auth/")):
        return RedirectResponse("/login.html", status_code=302)
    return err(401, "login required")


# ---------- 公開: 受信ページ関連 ----------
@app.get("/config.js")
async def config_js() -> Response:
    cfg = {
        "subscribeEnabled": subscribe_enabled,
        "firebase": settings.firebase_web_config if subscribe_enabled else None,
        "vapidKey": settings.vapid_key if subscribe_enabled else None,
    }
    return Response(f"window.APP_CONFIG = {json.dumps(cfg)};", media_type="application/javascript")


@app.get("/firebase-messaging-sw.js")
async def messaging_sw() -> Response:
    if not subscribe_enabled:
        return Response(status_code=404)
    js = f"""importScripts('{FIREBASE_SDK}/firebase-app-compat.js');
importScripts('{FIREBASE_SDK}/firebase-messaging-compat.js');
firebase.initializeApp({json.dumps(settings.firebase_web_config)});
firebase.messaging();
"""
    return Response(js, media_type="application/javascript")


@app.post("/api/subscribe")
async def api_subscribe(request: Request) -> Response:
    if not subscribe_enabled:
        return err(404, "subscribe disabled")
    token = (await read_json(request)).get("token")
    if not isinstance(token, str) or not token:
        return err(400, "token is required")
    try:
        return JSONResponse(await run_in_threadpool(push.subscribe, token))
    except Exception as e:  # noqa: BLE001
        return err(502, f"購読に失敗しました: {e}")


# ---------- 公開: ログイン ----------
@app.get("/auth/info")
async def auth_info(request: Request) -> dict:
    if isinstance(auth, BasicAuth):
        return {"mode": "basic"}
    return {
        "mode": auth.mode,
        "loggedIn": current_session(request) is not None,
        "hasPasskeys": len(auth.passkeys) > 0,
        "mailTo": mask_email(settings.recipient) if settings.recipient else None,
        "mailEnabled": auth.mail_enabled,
    }


@app.post("/auth/otp/send")
async def otp_send() -> dict:
    return await run_in_threadpool(otp_auth().resend_otp)


@app.post("/auth/otp/verify")
async def otp_verify(request: Request) -> Response:
    a = otp_auth()
    a.verify_otp(str((await read_json(request)).get("code") or ""))
    value, max_age = a.make_session("otp", OTP_SESSION_TTL_MS)
    resp = JSONResponse({"ok": True, "sessionMinutes": OTP_SESSION_TTL_MS // 60_000})
    set_session(resp, value, max_age)
    return resp


@app.post("/auth/passkey/login/options")
async def passkey_login_options() -> dict:
    return otp_auth().authentication_options()


@app.post("/auth/passkey/login/verify")
async def passkey_login_verify(request: Request) -> Response:
    a = otp_auth()
    data = await read_json(request)
    pk = a.authenticate(data.get("challengeId"), data.get("response") or {})
    value, max_age = a.make_session("passkey", PASSKEY_SESSION_TTL_MS, pk["id"])
    resp = JSONResponse({"ok": True})
    set_session(resp, value, max_age)
    return resp


@app.post("/auth/logout")
async def logout() -> Response:
    resp = JSONResponse({"ok": True})
    resp.delete_cookie("sid", path="/")
    return resp


# ---------- 要ログイン: API ----------
@app.get("/api/status")
async def api_status(request: Request) -> dict:
    require_admin(request)
    return {"backend": "python", "fcmMode": push.mode, "topic": settings.fcm_topic,
            "subscribeEnabled": subscribe_enabled, "authMode": auth.mode}


@app.get("/api/history")
async def api_history(request: Request) -> list:
    require_admin(request)
    with history_lock:
        return list(history)


@app.post("/api/notify")
async def api_notify(request: Request) -> Response:
    require_admin(request)
    data = await read_json(request)
    title = str(data.get("title") or "").strip()
    body = str(data.get("body") or "").strip()
    if not title and not body:
        return err(400, "通知タイトルか本文を入力してください")
    if len(title) > 100 or len(body) > 1000:
        return err(400, "タイトルは 100 文字、本文は 1000 文字までです")
    try:
        result = await run_in_threadpool(push.send, title, body)
    except Exception as e:  # noqa: BLE001
        log.error("FCM 送信に失敗: %s", e)
        return err(502, f"FCM 送信に失敗しました: {e}")
    entry = {"at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
             "title": title, "body": body, "push": result}
    with history_lock:
        history.appendleft(entry)
    return JSONResponse(entry)


@app.get("/auth/session")
async def auth_session(request: Request) -> dict:
    s = require_admin(request)
    a = otp_auth()
    return {
        "kind": s["kind"],
        "expiresAt": datetime.fromtimestamp(s["exp"] / 1000, tz=timezone.utc).isoformat().replace("+00:00", "Z"),
        "passkeys": [{k: p.get(k) for k in ("id", "name", "createdAt", "lastUsedAt")} for p in a.passkeys],
    }


@app.post("/auth/passkey/register/options")
async def passkey_register_options(request: Request) -> dict:
    require_admin(request)
    return otp_auth().registration_options()


@app.post("/auth/passkey/register/verify")
async def passkey_register_verify(request: Request) -> Response:
    require_admin(request)
    a = otp_auth()
    data = await read_json(request)
    pk = a.register(data.get("challengeId"), data.get("response") or {}, str(data.get("name") or ""))
    value, max_age = a.make_session("passkey", PASSKEY_SESSION_TTL_MS, pk["id"])
    resp = JSONResponse({"ok": True, "id": pk["id"]})
    set_session(resp, value, max_age)
    return resp


@app.delete("/auth/passkeys/{pid}")
async def passkey_delete(pid: str, request: Request) -> dict:
    require_admin(request)
    return {"deleted": otp_auth().delete_passkey(pid)}


# ---------- 静的ファイル（最後に評価） ----------
def safe_file(base: Path, rel: str) -> Path | None:
    p = (base / rel).resolve()
    if base not in p.parents or not p.is_file():
        return None
    return p


@app.get("/{path:path}")
async def static_files(path: str, request: Request) -> Response:
    if path and (p := safe_file(PUBLIC_DIR, path)):
        return FileResponse(p, headers={"Cache-Control": "no-cache"})
    require_admin(request)
    if p := safe_file(ADMIN_DIR, path or "index.html"):
        return FileResponse(p, headers={"Cache-Control": "no-cache"})
    return err(404, "not found")
