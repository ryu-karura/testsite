"""管理画面の認証。

- BasicAuth: ADMIN_PASS が設定されているとき。
- OtpPasskeyAuth: ADMIN_PASS が空のとき。メールのワンタイムパスワード → パスキー登録 → パスキーで永続ログイン。

CGI はリクエストごとにプロセスが分かれるため、OTP・チャレンジは DATA_DIR/runtime/ にファイルで持つ
（Docker では起動時に消去する。レンタルサーバーでは期限切れで自然に無効になる）。
"""
import base64
import hashlib
import hmac
import json
import math
import os
import secrets

from . import webauthn
from .mailer import send_mail
from .support import ApiError, b64u, b64u_decode, iso, log, mask_email, now_ms, read_json, update_json

MIN_MS = 60000
OTP_TTL_MS = 15 * MIN_MS
OTP_SESSION_TTL_MS = 15 * MIN_MS
PASSKEY_SESSION_TTL_MS = 400 * 24 * 60 * MIN_MS
OTP_MAX_ATTEMPTS = 5
OTP_RESEND_INTERVAL_MS = 60000
CHALLENGE_TTL_MS = 5 * MIN_MS


class BasicAuth(object):
    MODE = "basic"

    def __init__(self, user, password):
        self._expected = hashlib.sha256(("%s:%s" % (user, password)).encode("utf-8")).digest()

    def check(self, authorization):
        given = b""
        if authorization and authorization.startswith("Basic "):
            try:
                given = base64.b64decode(authorization[6:], validate=True)
            except ValueError:
                given = b""
        return hmac.compare_digest(self._expected, hashlib.sha256(given).digest())


class OtpPasskeyAuth(object):
    MODE = "otp-passkey"

    def __init__(self, settings, smtp):
        self.s = settings
        self.smtp = smtp
        self.state_file = os.path.join(settings.data_dir, "auth-state.json")
        self.otp_file = os.path.join(settings.runtime_dir, "otp.json")
        self.challenge_file = os.path.join(settings.runtime_dir, "challenges.json")

        def init(st):
            if "sessionSecret" not in st:
                st.update({"sessionSecret": b64u(secrets.token_bytes(32)),
                           "userId": b64u(secrets.token_bytes(16)), "passkeys": []})
            return dict(st)

        self.state = update_json(self.state_file, init)

    def passkeys(self):
        return self.state["passkeys"]

    def mail_enabled(self):
        return self.smtp is not None and bool(self.s.recipient)

    def _update_state(self, fn):
        box = {}

        def run(st):
            box["result"] = fn(st)
            box["state"] = json.loads(json.dumps(st))

        update_json(self.state_file, run)
        self.state = box["state"]
        return box["result"]

    # ---------- セッション Cookie ----------
    def _sign(self, body):
        mac = hmac.new(self.state["sessionSecret"].encode("ascii"), body.encode("ascii"), hashlib.sha256).digest()
        return b64u(mac)

    def make_session(self, kind, ttl_ms, cred=None):
        payload = {"kind": kind, "exp": now_ms() + ttl_ms}
        if cred is not None:
            payload["cred"] = cred
        body = b64u(json.dumps(payload, separators=(",", ":")).encode("utf-8"))
        return "%s.%s" % (body, self._sign(body)), ttl_ms // 1000

    def read_session(self, raw):
        if not raw or "." not in raw:
            return None
        body, mac = raw.split(".", 1)
        try:
            if not hmac.compare_digest(self._sign(body), mac):
                return None
            s = json.loads(b64u_decode(body).decode("utf-8"))
        except (ValueError, UnicodeError, TypeError):
            return None
        if not isinstance(s, dict) or s.get("exp", 0) < now_ms():
            return None
        if s.get("kind") == "passkey" and s.get("cred") not in [p["id"] for p in self.passkeys()]:
            return None
        return s

    # ---------- OTP ----------
    def _hash_otp(self, code):
        return hashlib.sha256((self.state["sessionSecret"] + ":" + code).encode("utf-8")).hexdigest()

    def issue_and_send_otp(self, reason, base_path=""):
        code = "%06d" % secrets.randbelow(1000000)
        h = self._hash_otp(code)

        def put(o):
            o.clear()
            o.update({"hash": h, "exp": now_ms() + OTP_TTL_MS, "attempts": 0, "lastSentAt": now_ms()})

        update_json(self.otp_file, put)
        if not self.mail_enabled():
            log("[auth] メール未設定（SMTP_URL / 宛先）のため OTP をログにのみ出力: %s（15 分有効, %s）" % (code, reason))
            return {"sent": False}
        text = "\n".join([
            "%s さん" % self.s.owner_name,
            "",
            "管理画面のワンタイムパスワード: %s" % code,
            "有効期限: 15 分（1 回のみ使用可能）",
            "ログイン: %s%s/login.html" % (self.s.origin, base_path),
            "",
            "ログイン後にパスキーを登録すると、以降はパスキーでログインできます。",
            "送信理由: %s" % reason,
        ])
        try:
            send_mail(self.smtp, self.s.mail_from, self.s.recipient,
                      "[fcm-notify] 管理画面のワンタイムパスワード: %s" % code, text)
        except Exception as e:  # noqa: BLE001 — 送信失敗はログに出して OTP をログで渡す
            log("[auth] OTP メール送信に失敗: %s %s" % (type(e).__name__, e))
            log("[auth] 送信失敗のため OTP をログに出力: %s（15 分有効, %s）" % (code, reason))
            return {"sent": False}
        log("[auth] OTP をメール送信: %s（%s）" % (mask_email(self.s.recipient), reason))
        return {"sent": True}

    def resend_otp(self, base_path=""):
        last = int((read_json(self.otp_file, {}) or {}).get("lastSentAt", 0))
        wait = last + OTP_RESEND_INTERVAL_MS - now_ms()
        if wait > 0:
            raise ApiError(429, "%d 秒後に再送できます" % math.ceil(wait / 1000))
        return self.issue_and_send_otp("ログイン画面から再送", base_path)

    def verify_otp(self, code):
        code = str(code).strip()
        h = self._hash_otp(code)

        def check(o):
            if "hash" not in o or o.get("exp", 0) < now_ms():
                for k in ("hash", "exp", "attempts"):
                    o.pop(k, None)
                return ApiError(401, "OTP が無効です（期限切れ・未発行）。再送してください")
            o["attempts"] = o.get("attempts", 0) + 1
            if o["attempts"] > OTP_MAX_ATTEMPTS:
                for k in ("hash", "exp", "attempts"):
                    o.pop(k, None)
                return ApiError(401, "試行回数を超えました。再送してください")
            if not hmac.compare_digest(o["hash"], h):
                return ApiError(401, "OTP が違います")
            for k in ("hash", "exp", "attempts"):  # 1 回限り
                o.pop(k, None)
            return None

        error = update_json(self.otp_file, check)
        if error is not None:
            raise error

    # ---------- WebAuthn ----------
    def _put_challenge(self, challenge):
        cid = b64u(secrets.token_bytes(16))

        def put(c):
            now = now_ms()
            for k in [k for k, v in c.items() if v.get("exp", 0) < now]:
                del c[k]
            c[cid] = {"challenge": b64u(challenge), "exp": now + CHALLENGE_TTL_MS}

        update_json(self.challenge_file, put)
        return cid

    def _take_challenge(self, cid):
        item = update_json(self.challenge_file, lambda c: c.pop(str(cid), None))
        if item is None or item.get("exp", 0) < now_ms():
            raise ApiError(400, "チャレンジが無効です。やり直してください")
        return b64u_decode(item["challenge"])

    def registration_options(self):
        challenge = secrets.token_bytes(32)
        opts = webauthn.registration_options(self.s.rp_id, "fcm-notify", b64u_decode(self.state["userId"]),
                                             self.s.owner_name, challenge, self.passkeys())
        return {"challengeId": self._put_challenge(challenge), "options": opts}

    def register(self, challenge_id, response, name):
        challenge = self._take_challenge(challenge_id)
        try:
            data = webauthn.verify_registration(response, challenge, self.s.origin, self.s.rp_id)
        except webauthn.WebAuthnError as e:
            raise ApiError(400, "検証に失敗しました: %s" % e)
        if data["id"] in [p["id"] for p in self.passkeys()]:
            raise ApiError(400, "このパスキーは登録済みです")
        pk = dict(data)
        pk.update({
            "name": str(name or "").strip()[:50] or "パスキー %d" % (len(self.passkeys()) + 1),
            "createdAt": iso(now_ms()),
            "lastUsedAt": None,
        })
        self._update_state(lambda st: st["passkeys"].append(pk))
        return pk

    def authentication_options(self):
        challenge = secrets.token_bytes(32)
        return {"challengeId": self._put_challenge(challenge),
                "options": webauthn.authentication_options(self.s.rp_id, challenge)}

    def authenticate(self, challenge_id, response):
        challenge = self._take_challenge(challenge_id)
        pk = next((p for p in self.passkeys() if p["id"] == response.get("id")), None)
        if pk is None:
            raise ApiError(401, "登録されていないパスキーです")
        try:
            counter = webauthn.verify_authentication(response, challenge, self.s.origin, self.s.rp_id, pk,
                                                     b64u_decode(self.state["userId"]))
        except webauthn.WebAuthnError as e:
            raise ApiError(401, "検証に失敗しました: %s" % e)

        def save(st):
            for p in st["passkeys"]:
                if p["id"] == pk["id"]:
                    p["counter"] = counter
                    p["lastUsedAt"] = iso(now_ms())

        self._update_state(save)
        return pk

    def delete_passkey(self, pid):
        def remove(st):
            before = len(st["passkeys"])
            st["passkeys"] = [p for p in st["passkeys"] if p["id"] != pid]
            return before - len(st["passkeys"])

        return self._update_state(remove)

    def on_start(self):
        log("[auth] OTP + パスキー認証（origin: %s, 登録済みパスキー: %d）" % (self.s.origin, len(self.passkeys())))
        if not self.passkeys():
            self.issue_and_send_otp("起動時（パスキー未登録）")
