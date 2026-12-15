"""fcm-notify Python バックエンド（WSGI。Apache の CGI から wsgiref.handlers.CGIHandler で動かす）。

仕様: docs/fcm-notify/01-api.md。フレームワークは使わず標準ライブラリだけで書く
（レンタルサーバーでコンパイルが要るパッケージを入れられないため）。
"""
import json
import os
import posixpath
import re
from http.cookies import CookieError, SimpleCookie
from urllib.parse import unquote

from .auth import (OTP_SESSION_TTL_MS, PASSKEY_SESSION_TTL_MS, BasicAuth, OtpPasskeyAuth)
from .mailer import parse_smtp_url
from .push import Push
from .settings import Settings
from .support import ApiError, iso, log, mask_email, now_ms, read_json, update_json

FIREBASE_SDK = "https://www.gstatic.com/firebasejs/11.0.2"
HISTORY_MAX = 100
MAX_BODY = 1024 * 1024
STATUS_TEXT = {200: "OK", 302: "Found", 400: "Bad Request", 401: "Unauthorized", 404: "Not Found",
               405: "Method Not Allowed", 413: "Payload Too Large", 429: "Too Many Requests",
               500: "Internal Server Error", 502: "Bad Gateway"}
CONTENT_TYPES = {".html": "text/html; charset=utf-8", ".js": "application/javascript; charset=utf-8",
                 ".css": "text/css; charset=utf-8"}


class NeedLogin(Exception):
    pass


class Request(object):
    def __init__(self, environ, base_path):
        self.environ = environ
        self.method = environ.get("REQUEST_METHOD", "GET").upper()
        path = environ.get("PATH_INFO", "") or "/"
        # PATH_INFO は Apache が %xx をデコード済み（WSGI では latin-1 の文字列で渡る）
        try:
            path = path.encode("latin-1").decode("utf-8")
        except UnicodeError:
            pass
        self.path = path if path.startswith("/") else "/" + path
        self.base_path = base_path
        self._body = None
        self._drained = False

    def header(self, name):
        key = "HTTP_" + name.upper().replace("-", "_")
        return self.environ.get(key) or None

    def cookie(self, name):
        c = SimpleCookie()
        try:
            c.load(self.environ.get("HTTP_COOKIE", ""))
        except CookieError:
            return None
        return c[name].value if name in c else None

    def _length(self):
        try:
            return max(int(self.environ.get("CONTENT_LENGTH") or 0), 0)
        except ValueError:
            return 0

    def drain(self):
        """未読の本文を読み捨てる。CGI が本文を読まずに終了すると Apache が接続をリセットするため。"""
        if self._body is None and not self._drained:
            self._drained = True
            left = self._length()
            stream = self.environ["wsgi.input"]
            while left > 0:
                chunk = stream.read(min(left, 65536))
                if not chunk:
                    break
                left -= len(chunk)

    def json(self):
        if self._body is None:
            length = self._length()
            if length > MAX_BODY:
                raise ApiError(413, "request too large")
            self._drained = True
            raw = self.environ["wsgi.input"].read(length) if length > 0 else b""
            try:
                data = json.loads(raw.decode("utf-8")) if raw else {}
            except (ValueError, UnicodeError):
                raise ApiError(400, "JSON の形式が不正です")
            self._body = data if isinstance(data, dict) else {}
        return self._body


class Response(object):
    def __init__(self, status=200, body=b"", content_type=None, headers=None):
        self.status = status
        self.body = body
        self.headers = list(headers or [])
        if content_type:
            self.headers.append(("Content-Type", content_type))


def json_response(data, status=200):
    body = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return Response(status, body, "application/json; charset=utf-8")


def js_response(code):
    return Response(200, code.encode("utf-8"), "application/javascript; charset=utf-8")


def safe_file(base, rel):
    """base 配下の実在ファイルだけを返す（.. やシンボリックリンクで外に出るものは拒否）。"""
    base_real = os.path.realpath(base)
    p = os.path.realpath(os.path.join(base_real, rel.lstrip("/")))
    if not p.startswith(base_real + os.sep) or not os.path.isfile(p):
        return None
    return p


# 入口の種類。public: 利用者用（受信ページだけ）、admin: 管理者用（管理画面・ログインだけ）
MODES = ("public", "admin")
# 利用者用の入口だけが受け付けるパス。これ以外の API は管理者用の入口だけが受け付ける
PUBLIC_ROUTES = ("/config.js", "/firebase-messaging-sw.js", "/api/subscribe")


def resolve_mode(mode):
    mode = (mode or os.environ.get("APP_MODE") or "public").strip().lower()
    if mode not in MODES:
        raise ValueError("APP_MODE は public か admin: %s" % mode)
    return mode


class App(object):
    def __init__(self, app_dir, settings=None, quiet=True, mode=None):
        self.mode = resolve_mode(mode)
        self.s = settings or Settings(app_dir)
        self.push = Push(self.s)
        if self.mode == "public":
            self.auth = None  # 利用者用の入口ではログインを扱わない
        elif self.s.admin_pass:
            self.auth = BasicAuth(self.s.admin_user, self.s.admin_pass)
        else:
            self.auth = OtpPasskeyAuth(self.s, parse_smtp_url(self.s.smtp_url, quiet))
        self.subscribe_enabled = (self.push.enabled and self.s.firebase_web_config is not None
                                  and bool(self.s.vapid_key))
        self.history_file = os.path.join(self.s.runtime_dir, "history.json")
        self.routes = [
            ("GET", "/config.js", self.config_js),
            ("GET", "/firebase-messaging-sw.js", self.messaging_sw),
            ("POST", "/api/subscribe", self.subscribe),
            ("GET", "/auth/info", self.auth_info),
            ("POST", "/auth/otp/send", self.otp_send),
            ("POST", "/auth/otp/verify", self.otp_verify),
            ("POST", "/auth/passkey/login/options", self.login_options),
            ("POST", "/auth/passkey/login/verify", self.login_verify),
            ("POST", "/auth/logout", self.logout),
            ("GET", "/api/status", self.status),
            ("GET", "/api/history", self.history),
            ("POST", "/api/notify", self.notify),
            ("GET", "/auth/session", self.session_info),
            ("POST", "/auth/passkey/register/options", self.register_options),
            ("POST", "/auth/passkey/register/verify", self.register_verify),
            ("DELETE", re.compile(r"^/auth/passkeys/([^/]+)$"), self.delete_passkey),
        ]

    # ---------- 起動時（Docker の entrypoint から 1 回） ----------
    def startup(self):
        if isinstance(self.auth, OtpPasskeyAuth):
            self.auth.on_start()
        log("listening on :8080 (backend: python, FCM: %s, topic: %s, auth: %s)"
            % (self.push.mode, self.s.fcm_topic, self.auth.MODE if self.auth else "-"))

    # ---------- WSGI ----------
    def __call__(self, environ, start_response):
        # CGI では SCRIPT_NAME が /<設置パス>/index.cgi になる。設置パスを base_path とする
        script = environ.get("SCRIPT_NAME", "") or ""
        base = posixpath.dirname(script) if script.endswith(".cgi") else script
        base = base.rstrip("/")
        req = Request(environ, base)
        try:
            res = self.dispatch(req)
        except ApiError as e:
            res = json_response({"error": e.message}, e.status)
        except NeedLogin:
            res = self.need_login(req)
        except Exception as e:  # noqa: BLE001
            log("internal error: %s: %s" % (type(e).__name__, e))
            res = json_response({"error": "internal error"}, 500)
        req.drain()
        status = "%d %s" % (res.status, STATUS_TEXT.get(res.status, ""))
        headers = res.headers + [("Content-Length", str(len(res.body)))]
        start_response(status, headers)
        return [res.body] if req.method != "HEAD" else [b""]

    def dispatch(self, req):
        method = "GET" if req.method == "HEAD" else req.method
        allowed = False
        for m, pattern, handler in self.routes:
            if isinstance(pattern, str):
                match = req.path == pattern
                args = ()
            else:
                found = pattern.match(req.path)
                match = found is not None
                args = tuple(unquote(g) for g in found.groups()) if found else ()
            if match:
                # 入口の種類に合わないパスは、存在しないものとして扱う
                if (pattern in PUBLIC_ROUTES) != (self.mode == "public"):
                    raise ApiError(404, "not found")
                if m == method:
                    return handler(req, *args)
                allowed = True
        if allowed:
            raise ApiError(405, "method not allowed")
        if method != "GET":
            raise ApiError(404, "not found")
        return self.static(req)

    # ---------- 認証まわり ----------
    def otp(self):
        if not isinstance(self.auth, OtpPasskeyAuth):
            raise ApiError(404, "not found")
        return self.auth

    def current_session(self, req):
        if isinstance(self.auth, BasicAuth):
            authz = req.header("Authorization") or req.environ.get("REDIRECT_HTTP_AUTHORIZATION")
            return {} if self.auth.check(authz) else None
        return self.auth.read_session(req.cookie("sid"))

    def require_admin(self, req):
        s = self.current_session(req)
        if s is None:
            raise NeedLogin()
        return s

    def need_login(self, req):
        if isinstance(self.auth, BasicAuth):
            return Response(401, b"Unauthorized", "text/plain; charset=utf-8",
                            [("WWW-Authenticate", 'Basic realm="fcm-notify admin", charset="UTF-8"')])
        if req.method in ("GET", "HEAD") and not req.path.startswith(("/api/", "/auth/")):
            return Response(302, b"", None, [("Location", req.base_path + "/login.html")])
        return json_response({"error": "login required"}, 401)

    def set_session(self, req, res, value, max_age):
        cookie = "sid=%s; Path=%s/; HttpOnly; SameSite=Strict; Max-Age=%d" % (value, req.base_path, max_age)
        if self.s.secure_cookie:
            cookie += "; Secure"
        res.headers.append(("Set-Cookie", cookie))
        return res

    # ---------- 公開: 受信ページ ----------
    def config_js(self, req):
        cfg = {
            "subscribeEnabled": self.subscribe_enabled,
            "firebase": self.s.firebase_web_config if self.subscribe_enabled else None,
            "vapidKey": self.s.vapid_key if self.subscribe_enabled else None,
        }
        return js_response("window.APP_CONFIG = %s;" % json.dumps(cfg, separators=(",", ":")))

    def messaging_sw(self, req):
        if not self.subscribe_enabled:
            return Response(404)
        cfg = json.dumps(self.s.firebase_web_config, separators=(",", ":"))
        return js_response("importScripts('%s/firebase-app-compat.js');\nimportScripts('%s/firebase-messaging-compat.js');\n"
                           "firebase.initializeApp(%s);\nfirebase.messaging();\n" % (FIREBASE_SDK, FIREBASE_SDK, cfg))

    def subscribe(self, req):
        if not self.subscribe_enabled:
            raise ApiError(404, "subscribe disabled")
        token = req.json().get("token")
        if not isinstance(token, str) or not token:
            raise ApiError(400, "token is required")
        try:
            return json_response(self.push.subscribe(token))
        except Exception as e:  # noqa: BLE001
            raise ApiError(502, "購読に失敗しました: %s" % e)

    # ---------- 公開: ログイン ----------
    def auth_info(self, req):
        if isinstance(self.auth, BasicAuth):
            return json_response({"mode": BasicAuth.MODE})
        return json_response({
            "mode": OtpPasskeyAuth.MODE,
            "loggedIn": self.current_session(req) is not None,
            "hasPasskeys": bool(self.auth.passkeys()),
            "mailTo": mask_email(self.s.recipient) if self.s.recipient else None,
            "mailEnabled": self.auth.mail_enabled(),
        })

    def otp_send(self, req):
        return json_response(self.otp().resend_otp(req.base_path))

    def otp_verify(self, req):
        a = self.otp()
        a.verify_otp(req.json().get("code", ""))
        value, age = a.make_session("otp", OTP_SESSION_TTL_MS)
        return self.set_session(req, json_response({"ok": True, "sessionMinutes": 15}), value, age)

    def login_options(self, req):
        return json_response(self.otp().authentication_options())

    def login_verify(self, req):
        a = self.otp()
        b = req.json()
        pk = a.authenticate(b.get("challengeId"), b.get("response") if isinstance(b.get("response"), dict) else {})
        value, age = a.make_session("passkey", PASSKEY_SESSION_TTL_MS, pk["id"])
        return self.set_session(req, json_response({"ok": True}), value, age)

    def logout(self, req):
        return self.set_session(req, json_response({"ok": True}), "", 0)

    # ---------- 要ログイン: API ----------
    def status(self, req):
        self.require_admin(req)
        return json_response({
            "backend": "python",
            "fcmMode": self.push.mode,
            "topic": self.s.fcm_topic,
            "subscribeEnabled": self.subscribe_enabled,
            "authMode": self.auth.MODE,
        })

    def history(self, req):
        self.require_admin(req)
        return json_response(read_json(self.history_file, []) or [])

    def notify(self, req):
        self.require_admin(req)
        b = req.json()
        title = str(b.get("title") or "").strip()
        body = str(b.get("body") or "").strip()
        if not title and not body:
            raise ApiError(400, "通知タイトルか本文を入力してください")
        if len(title) > 100 or len(body) > 1000:
            raise ApiError(400, "タイトルは 100 文字、本文は 1000 文字までです")
        try:
            result = self.push.send(title, body)
        except Exception as e:  # noqa: BLE001
            log("FCM 送信に失敗: %s" % e)
            raise ApiError(502, "FCM 送信に失敗しました: %s" % e)
        entry = {"at": iso(now_ms()), "title": title, "body": body, "push": result}

        def add(h):
            h.insert(0, entry)
            del h[HISTORY_MAX:]

        update_json(self.history_file, add, default=[])
        return json_response(entry)

    def session_info(self, req):
        s = self.require_admin(req)
        a = self.otp()
        return json_response({
            "kind": s["kind"],
            "expiresAt": iso(int(s["exp"])),
            "passkeys": [{"id": p["id"], "name": p["name"], "createdAt": p["createdAt"],
                          "lastUsedAt": p["lastUsedAt"]} for p in a.passkeys()],
        })

    def register_options(self, req):
        self.require_admin(req)
        return json_response(self.otp().registration_options())

    def register_verify(self, req):
        self.require_admin(req)
        a = self.otp()
        b = req.json()
        pk = a.register(b.get("challengeId"), b.get("response") if isinstance(b.get("response"), dict) else {},
                        b.get("name") or "")
        value, age = a.make_session("passkey", PASSKEY_SESSION_TTL_MS, pk["id"])
        return self.set_session(req, json_response({"ok": True, "id": pk["id"]}), value, age)

    def delete_passkey(self, req, pid):
        self.require_admin(req)
        return json_response({"deleted": self.otp().delete_passkey(pid)})

    # ---------- 静的ファイル（最後に評価） ----------
    def static(self, req):
        rel = req.path.lstrip("/")
        if self.mode == "public":
            # 利用者用: 受信ページだけ（入口の URL を開くと受信ページ）
            f = safe_file(os.path.join(self.s.frontend_dir, "public"), rel or "subscribe.html")
            if f:
                return self.file(f)
            raise ApiError(404, "not found")
        # 管理者用: ログイン画面とその部品はログインなしで返す。それ以外はログインが必要
        if rel:
            f = safe_file(os.path.join(self.s.frontend_dir, "login"), rel)
            if f:
                return self.file(f)
        self.require_admin(req)
        f = safe_file(os.path.join(self.s.frontend_dir, "admin"), rel or "index.html")
        if f:
            return self.file(f)
        raise ApiError(404, "not found")

    @staticmethod
    def file(path):
        with open(path, "rb") as fh:
            data = fh.read()
        ctype = CONTENT_TYPES.get(os.path.splitext(path)[1], "application/octet-stream")
        return Response(200, data, ctype, [("Cache-Control", "no-cache")])
