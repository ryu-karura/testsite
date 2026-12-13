"""管理画面の認証。

- ADMIN_PASS あり: Basic 認証
- ADMIN_PASS なし: メールのワンタイムパスワード（15 分・1 回限り）→ パスキー登録 → パスキーで永続ログイン
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import secrets
import threading
import time
from datetime import datetime, timezone

from webauthn import (
    generate_authentication_options,
    generate_registration_options,
    options_to_json,
    verify_authentication_response,
    verify_registration_response,
)
from webauthn.helpers import base64url_to_bytes, bytes_to_base64url
from webauthn.helpers.structs import (
    AuthenticatorSelectionCriteria,
    AuthenticatorTransport,
    PublicKeyCredentialDescriptor,
    ResidentKeyRequirement,
    UserVerificationRequirement,
)

from . import mailer
from .config import Settings

log = logging.getLogger("fcm-notify.auth")

MIN_MS = 60_000
OTP_TTL_MS = 15 * MIN_MS
OTP_SESSION_TTL_MS = 15 * MIN_MS
PASSKEY_SESSION_TTL_MS = 400 * 24 * 60 * MIN_MS
OTP_MAX_ATTEMPTS = 5
OTP_RESEND_INTERVAL_MS = 60_000
CHALLENGE_TTL_MS = 5 * MIN_MS


class AuthError(Exception):
    """API エラー（status と日本語メッセージ）。"""

    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


def now_ms() -> int:
    return int(time.time() * 1000)


def iso(ms: int) -> str:
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).isoformat().replace("+00:00", "Z")


def b64u(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def b64u_decode(s: str) -> bytes:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


class BasicAuth:
    mode = "basic"

    def __init__(self, user: str, password: str):
        self._expected = hashlib.sha256(f"{user}:{password}".encode()).digest()

    def check(self, authorization: str | None) -> bool:
        given = ""
        if authorization and authorization.startswith("Basic "):
            try:
                given = base64.b64decode(authorization[6:]).decode()
            except ValueError:
                given = ""
        return hmac.compare_digest(hashlib.sha256(given.encode()).digest(), self._expected)


class OtpPasskeyAuth:
    mode = "otp-passkey"

    def __init__(self, settings: Settings):
        self.s = settings
        self.state_file = settings.data_dir / "auth-state.json"
        self.lock = threading.Lock()
        self.state = self._load_state()
        self.smtp = mailer.parse_smtp_url(settings.smtp_url)
        self.otp: dict | None = None  # {hash, exp, attempts}
        self.last_sent_at = 0
        self.challenges: dict[str, tuple[bytes, int]] = {}

    # ---------- 永続状態 ----------
    def _load_state(self) -> dict:
        try:
            return json.loads(self.state_file.read_text(encoding="utf-8"))
        except (FileNotFoundError, json.JSONDecodeError):
            state = {
                "sessionSecret": b64u(secrets.token_bytes(32)),
                "userId": b64u(secrets.token_bytes(16)),
                "passkeys": [],
            }
            self._write_state(state)
            return state

    def _write_state(self, state: dict) -> None:
        self.state_file.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.state_file.with_suffix(".tmp")
        tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp.chmod(0o600)
        tmp.replace(self.state_file)

    def _save(self) -> None:
        self._write_state(self.state)

    @property
    def passkeys(self) -> list[dict]:
        return self.state["passkeys"]

    # ---------- セッション Cookie ----------
    def _sign(self, body: str) -> str:
        return b64u(hmac.new(self.state["sessionSecret"].encode(), body.encode(), hashlib.sha256).digest())

    def make_session(self, kind: str, ttl_ms: int, cred: str | None = None) -> tuple[str, int]:
        payload = {"kind": kind, "exp": now_ms() + ttl_ms}
        if cred:
            payload["cred"] = cred
        body = b64u(json.dumps(payload, separators=(",", ":")).encode())
        return f"{body}.{self._sign(body)}", ttl_ms // 1000

    def read_session(self, raw: str | None) -> dict | None:
        if not raw or "." not in raw:
            return None
        body, mac = raw.split(".", 1)
        if not hmac.compare_digest(mac, self._sign(body)):
            return None
        try:
            s = json.loads(b64u_decode(body))
        except ValueError:
            return None
        if s.get("exp", 0) < now_ms():
            return None
        if s.get("kind") == "passkey" and not any(p["id"] == s.get("cred") for p in self.passkeys):
            return None
        return s

    # ---------- OTP ----------
    def _hash_otp(self, code: str) -> str:
        return hashlib.sha256(f"{self.state['sessionSecret']}:{code}".encode()).hexdigest()

    @property
    def mail_enabled(self) -> bool:
        return self.smtp is not None and bool(self.s.recipient)

    def issue_and_send_otp(self, reason: str) -> dict:
        code = f"{secrets.randbelow(1_000_000):06d}"
        with self.lock:
            self.otp = {"hash": self._hash_otp(code), "exp": now_ms() + OTP_TTL_MS, "attempts": 0}
            self.last_sent_at = now_ms()
        if not self.mail_enabled:
            log.warning("[auth] メール未設定（SMTP_URL / 宛先）のため OTP をログにのみ出力: %s（15 分有効, %s）", code, reason)
            return {"sent": False}
        text = "\n".join([
            f"{self.s.owner_name} さん",
            "",
            f"管理画面のワンタイムパスワード: {code}",
            "有効期限: 15 分（1 回のみ使用可能）",
            f"ログイン: {self.s.origin}/login.html",
            "",
            "ログイン後にパスキーを登録すると、以降はパスキーでログインできます。",
            f"送信理由: {reason}",
        ])
        try:
            mailer.send_mail(self.smtp, self.s.mail_from, self.s.recipient,
                             f"[fcm-notify] 管理画面のワンタイムパスワード: {code}", text)
        except Exception as e:  # noqa: BLE001 - 送信失敗は種類を問わずログ出力に切り替える
            log.error("[auth] OTP メール送信に失敗: %s %s", type(e).__name__, e)
            log.warning("[auth] 送信失敗のため OTP をログに出力: %s（15 分有効, %s）", code, reason)
            return {"sent": False}
        log.info("[auth] OTP をメール送信: %s（%s）", mailer.mask_email(self.s.recipient), reason)
        return {"sent": True}

    def resend_otp(self) -> dict:
        wait = self.last_sent_at + OTP_RESEND_INTERVAL_MS - now_ms()
        if wait > 0:
            raise AuthError(429, f"{-(-wait // 1000)} 秒後に再送できます")
        return self.issue_and_send_otp("ログイン画面から再送")

    def verify_otp(self, code: str) -> None:
        with self.lock:
            otp = self.otp
            if not otp or otp["exp"] < now_ms():
                self.otp = None
                raise AuthError(401, "OTP が無効です（期限切れ・未発行）。再送してください")
            otp["attempts"] += 1
            if otp["attempts"] > OTP_MAX_ATTEMPTS:
                self.otp = None
                raise AuthError(401, "試行回数を超えました。再送してください")
            if not hmac.compare_digest(self._hash_otp(code.strip()), otp["hash"]):
                raise AuthError(401, "OTP が違います")
            self.otp = None  # 1 回限り

    # ---------- WebAuthn チャレンジ ----------
    def _put_challenge(self, challenge: bytes) -> str:
        cid = b64u(secrets.token_bytes(16))
        with self.lock:
            t = now_ms()
            self.challenges = {k: v for k, v in self.challenges.items() if v[1] >= t}
            self.challenges[cid] = (challenge, t + CHALLENGE_TTL_MS)
        return cid

    def _take_challenge(self, cid: str | None) -> bytes:
        with self.lock:
            item = self.challenges.pop(cid or "", None)
        if not item or item[1] < now_ms():
            raise AuthError(400, "チャレンジが無効です。やり直してください")
        return item[0]

    # ---------- パスキー登録 ----------
    def registration_options(self) -> dict:
        options = generate_registration_options(
            rp_id=self.s.rp_id,
            rp_name="fcm-notify",
            user_name=self.s.owner_name,
            user_id=b64u_decode(self.state["userId"]),
            authenticator_selection=AuthenticatorSelectionCriteria(
                resident_key=ResidentKeyRequirement.REQUIRED,
                user_verification=UserVerificationRequirement.PREFERRED,
            ),
            exclude_credentials=[
                PublicKeyCredentialDescriptor(id=base64url_to_bytes(p["id"]), transports=_transports(p))
                for p in self.passkeys
            ],
        )
        return {"challengeId": self._put_challenge(options.challenge), "options": json.loads(options_to_json(options))}

    def register(self, challenge_id: str, response: dict, name: str) -> dict:
        challenge = self._take_challenge(challenge_id)
        try:
            v = verify_registration_response(
                credential=response, expected_challenge=challenge,
                expected_rp_id=self.s.rp_id, expected_origin=self.s.origin,
            )
        except Exception as e:  # noqa: BLE001 - ライブラリの検証例外をまとめて 400 にする
            raise AuthError(400, f"検証に失敗しました: {e}") from e
        pk = {
            "id": bytes_to_base64url(v.credential_id),
            "publicKey": bytes_to_base64url(v.credential_public_key),
            "counter": v.sign_count,
            "transports": (response.get("response") or {}).get("transports") or [],
            "name": (name or "").strip()[:50] or f"パスキー {len(self.passkeys) + 1}",
            "createdAt": iso(now_ms()),
            "lastUsedAt": None,
        }
        with self.lock:
            self.passkeys.append(pk)
            self._save()
        return pk

    # ---------- パスキーでログイン ----------
    def authentication_options(self) -> dict:
        options = generate_authentication_options(
            rp_id=self.s.rp_id, user_verification=UserVerificationRequirement.PREFERRED,
        )
        return {"challengeId": self._put_challenge(options.challenge), "options": json.loads(options_to_json(options))}

    def authenticate(self, challenge_id: str, response: dict) -> dict:
        challenge = self._take_challenge(challenge_id)
        pk = next((p for p in self.passkeys if p["id"] == response.get("id")), None)
        if not pk:
            raise AuthError(401, "登録されていないパスキーです")
        try:
            v = verify_authentication_response(
                credential=response, expected_challenge=challenge,
                expected_rp_id=self.s.rp_id, expected_origin=self.s.origin,
                credential_public_key=base64url_to_bytes(pk["publicKey"]),
                credential_current_sign_count=pk["counter"],
            )
        except Exception as e:  # noqa: BLE001
            raise AuthError(401, f"検証に失敗しました: {e}") from e
        with self.lock:
            pk["counter"] = v.new_sign_count
            pk["lastUsedAt"] = iso(now_ms())
            self._save()
        return pk

    def delete_passkey(self, pid: str) -> int:
        with self.lock:
            before = len(self.passkeys)
            self.state["passkeys"] = [p for p in self.passkeys if p["id"] != pid]
            self._save()
            return before - len(self.passkeys)

    def on_start(self) -> None:
        log.info("[auth] OTP + パスキー認証（origin: %s, 登録済みパスキー: %d）", self.s.origin, len(self.passkeys))
        if not self.passkeys:
            self.issue_and_send_otp("起動時（パスキー未登録）")


def _transports(pk: dict) -> list[AuthenticatorTransport]:
    out = []
    for t in pk.get("transports") or []:
        try:
            out.append(AuthenticatorTransport(t))
        except ValueError:
            pass
    return out
