"""FCM 送信・トピック購読（HTTP v1 API を標準ライブラリで直接呼ぶ。サービスアカウント未設定なら MOCK）。

アクセストークンはサービスアカウントの JWT（RS256）と交換して取得し、期限までファイルにキャッシュする。
"""
import json
import os
import time
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

import rsa
from pyasn1.codec.der import decoder as der_decoder

from .support import b64u, read_json, update_json

SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
TOKEN_URI = "https://oauth2.googleapis.com/token"


class PushError(Exception):
    pass


def load_private_key(pem):
    """サービスアカウントの PKCS#8 PEM（BEGIN PRIVATE KEY）から RSA 秘密鍵を読む。"""
    if "BEGIN RSA PRIVATE KEY" in pem:
        return rsa.PrivateKey.load_pkcs1(pem.encode("ascii"))
    body = "".join(line for line in pem.strip().splitlines() if not line.startswith("-----"))
    import base64

    der = base64.b64decode(body)
    info, _ = der_decoder.decode(der)  # PrivateKeyInfo ::= SEQUENCE { version, algorithm, privateKey OCTET STRING }
    return rsa.PrivateKey.load_pkcs1(bytes(info[2]), format="DER")


def make_jwt(sa, now=None):
    now = int(now or time.time())
    header = {"alg": "RS256", "typ": "JWT"}
    claims = {"iss": sa["client_email"], "scope": SCOPE, "aud": sa.get("token_uri") or TOKEN_URI,
              "iat": now, "exp": now + 3600}
    signing_input = "%s.%s" % (b64u(json.dumps(header, separators=(",", ":")).encode()),
                               b64u(json.dumps(claims, separators=(",", ":")).encode()))
    signature = rsa.sign(signing_input.encode("ascii"), load_private_key(sa["private_key"]), "SHA-256")
    return signing_input + "." + b64u(signature)


def _http_json(url, data=None, headers=None, form=False):
    body = None
    h = dict(headers or {})
    if data is not None:
        if form:
            body = urlencode(data).encode()
            h["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            body = json.dumps(data).encode()
            h["Content-Type"] = "application/json"
    req = Request(url, data=body, headers=h, method="POST" if body is not None else "GET")
    try:
        with urlopen(req, timeout=15) as res:
            return json.loads(res.read().decode("utf-8") or "{}")
    except HTTPError as e:
        detail = e.read().decode("utf-8", "replace")[:500]
        raise PushError("HTTP %d: %s" % (e.code, detail))


class Push(object):
    def __init__(self, settings):
        self.s = settings
        self.sa = settings.fcm_service_account
        self.topic = settings.fcm_topic
        self.token_file = os.path.join(settings.runtime_dir, "fcm-token.json")

    @property
    def enabled(self):
        return self.sa is not None

    @property
    def mode(self):
        return "FCM" if self.enabled else "MOCK"

    def _access_token(self):
        cached = read_json(self.token_file, {}) or {}
        if cached.get("token") and cached.get("exp", 0) > time.time() + 60:
            return cached["token"]
        res = _http_json(self.sa.get("token_uri") or TOKEN_URI, {
            "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": make_jwt(self.sa),
        }, form=True)
        token = res["access_token"]

        def save(d):
            d.clear()
            d.update({"token": token, "exp": time.time() + int(res.get("expires_in", 3600))})

        update_json(self.token_file, save)
        return token

    def send(self, title, body):
        if not self.enabled:
            return {"mode": "MOCK", "id": None}
        url = "https://fcm.googleapis.com/v1/projects/%s/messages:send" % self.sa["project_id"]
        res = _http_json(url, {"message": {"topic": self.topic, "notification": {"title": title, "body": body}}},
                         headers={"Authorization": "Bearer " + self._access_token()})
        return {"mode": "FCM", "id": res.get("name")}

    def subscribe(self, token):
        res = _http_json("https://iid.googleapis.com/iid/v1:batchAdd",
                         {"to": "/topics/" + self.topic, "registration_tokens": [token]},
                         headers={"Authorization": "Bearer " + self._access_token(), "access_token_auth": "true"})
        results = res.get("results") or [{}]
        error = results[0].get("error")
        return {"success": not error, "errors": [error] if error else []}
